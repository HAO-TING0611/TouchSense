"""量三路資料的相對延遲：錄一段「用手快速蓋住感測頭、停 2 秒、放開、停 2 秒」重複 5 次以上的資料集，
找出每一路各自在什麼時間變化。

    python -m fusion.measure_lag D:\\TouchSense\\fusion\\data\\cover --write

每一路各看一個數字：相機是畫面平均亮度（蓋住變暗），ToF 是有效區的距離中位數（蓋住會降到 100 mm 以下，
或整片無效，都算成 0），熱像是整張的平均溫度（手是熱的）。
把數字換成 0–1（第 10 百分位到第 90 百分位），用穿過 0.5 的時間（相鄰兩筆之間線性內插）當成變化的時間。
蓋住和放開各算一次；離中位數太遠的（配錯對）不算，其餘取平均。
一次的誤差大約是半個取樣間隔（熱像 8 Hz 時 ±60 ms），所以要多做幾次：蓋住、放開共 20 次時，結果的誤差約 ±10 ms。

正負號：以相機為基準。結果 = 同一個動作，這一路「收到」的時間減相機「收到」的時間。
        正的 = 比相機晚到，負的 = 比相機早到（JPEG 走 Wi-Fi 比較慢，ToF 常常是負的）。
寫進校正檔 latency_s 時 rgb 填 0，tof、thermal 填這個差值；融合時「收到的時間 − latency_s」就是三路對齊後的時間
（對齊到相機收到的時間，不是真正的取樣時間；三路之間只需要相對關係）。
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path
from typing import Iterable

import cv2
import numpy as np

from . import dataset
from .calib_camera import CALIB_PATH, load_calib, save_calib
from .dataset import Event

NAMES = {"rgb": "相機", "tof": "距離", "thermal": "熱像"}
CONTRAST = {"rgb": 30.0, "tof": 100.0, "thermal": 1.0}      # 蓋住和沒蓋住至少要差這麼多（灰階、mm、℃）才算看得出來
COVERED_MM = 100.0                                           # 蓋住時 ToF 應該低於這個距離


def signals(events: Iterable[Event]) -> dict[str, tuple[np.ndarray, np.ndarray]]:
    """每一路的（時間, 數值）。rgb 可以是 JPEG 位元組或解好的影像。"""
    out: dict[str, list] = {"rgb": [], "tof": [], "thermal": []}
    for ev in events:
        if ev.kind == "rgb":
            image = cv2.imdecode(ev.data, cv2.IMREAD_REDUCED_GRAYSCALE_4) if ev.data.ndim == 1 else ev.data
            if image is None:
                continue
            value = float(image.mean())
        elif ev.kind == "tof":
            valid = ev.data[ev.data > 0]
            value = float(np.median(valid)) if valid.size >= 16 else 0.0     # 有效的不到四分之一：貼太近量不到，當成 0
        else:
            if not np.isfinite(ev.data).any():
                continue
            value = float(np.nanmean(ev.data))
        out[ev.kind].append((ev.t, value))
    return {k: (np.array([t for t, _ in v]), np.array([x for _, x in v])) for k, v in out.items()}


def levels(v: np.ndarray) -> tuple[float, float]:
    """沒蓋住和蓋住的兩個水準（第 10、第 90 百分位）。"""
    lo, hi = np.percentile(v, [10, 90])
    return float(lo), float(hi)


def edges(t: np.ndarray, v: np.ndarray, min_contrast: float) -> list[float]:
    """數值在兩個水準之間切換的時間。高低差不到 min_contrast 就回傳空的。

    換成 0–1 之後，超過 0.7 或低於 0.3 才算換邊（避免雜訊來回跳），時間取穿過 0.5 的那一刻。
    """
    if len(v) < 4:
        return []
    lo, hi = levels(v)
    if hi - lo < min_contrast:
        return []
    s = (v - lo) / (hi - lo)
    out, high, since = [], s[0] > 0.5, 0
    for i in range(1, len(s)):
        if (not high and s[i] > 0.7) or (high and s[i] < 0.3):
            j = i
            while j - 1 > since and (s[j - 1] > 0.5) != high:    # 往回找到還在原來那一邊的最後一筆
                j -= 1
            a, b = s[j - 1], s[j]
            out.append(float(t[j - 1] + (0.5 - a) / (b - a) * (t[j] - t[j - 1])) if (a > 0.5) != (b > 0.5) else float(t[j]))
            high, since = not high, i
    return out


def measure(sig: dict[str, tuple[np.ndarray, np.ndarray]], window: float = 1.0) -> dict:
    """回傳每一路的結果：edges 變化的時間、lags 和相機配對後的時間差、lag 相對於相機的延遲（秒，沒有就是 None）、
    spread 各次的分散程度、error 平均值的標準誤差。"""
    out = {}
    for k, (t, v) in sig.items():
        e = edges(t, v, CONTRAST[k])
        out[k] = {"n": len(t), "edges": e, "lags": [], "lag": None, "spread": None, "error": None,
                  "levels": levels(v) if len(v) else (0.0, 0.0), "rate": (len(t) - 1) / (t[-1] - t[0]) if len(t) > 1 and t[-1] > t[0] else 0.0}
    cam = out["rgb"]["edges"]
    for k in ("tof", "thermal"):
        other = np.array(out[k]["edges"])
        if not len(other):
            continue
        for tc in cam:
            d = other - tc
            i = int(np.abs(d).argmin())
            if abs(d[i]) <= window:
                out[k]["lags"].append(float(d[i]))
        if out[k]["lags"]:
            lags = np.array(out[k]["lags"])
            mid = np.median(lags)
            spread = 1.4826 * np.median(np.abs(lags - mid))                                 # 中位數絕對偏差換成標準差
            good = lags[np.abs(lags - mid) <= max(3 * spread, 0.05)]
            out[k].update(lag=float(good.mean()), spread=float(spread), error=float(good.std() / np.sqrt(len(good))))
    if cam:
        out["rgb"].update(lag=0.0, spread=0.0, error=0.0)
    return out


def report(out: dict) -> str:
    lines = []
    for k in ("rgb", "tof", "thermal"):
        o = out[k]
        lo, hi = o["levels"]
        lines.append(f"{NAMES[k]}：{o['n']} 筆（{o['rate']:.1f} 幀/秒），兩個水準 {lo:.1f} 和 {hi:.1f}，找到 {len(o['edges'])} 次變化")
        if not o["edges"]:
            lines.append(f"  看不出蓋住和放開的差別（高低差要超過 {CONTRAST[k]:g}）")
    if out["tof"]["edges"] and out["tof"]["levels"][0] >= COVERED_MM:
        lines.append(f"注意：蓋住時 ToF 還有 {out['tof']['levels'][0]:.0f} mm，沒有低於 {COVERED_MM:.0f} mm，可能沒有蓋緊")
    if not out["rgb"]["edges"]:
        lines.append("相機沒有找到變化，沒辦法比較")
        return "\n".join(lines)
    for k in ("tof", "thermal"):
        o = out[k]
        if o["lag"] is None:
            lines.append(f"{NAMES[k]}：沒有和相機配得上的變化")
            continue
        word = "晚" if o["lag"] >= 0 else "早"
        lines.append(f"{NAMES[k]}比相機{word}到 {abs(o['lag']) * 1000:.0f} ms（{len(o['lags'])} 次，各次分散 ±{o['spread'] * 1000:.0f} ms，"
                     f"平均值的誤差約 ±{o['error'] * 1000:.0f} ms）　latency_s[{k}] = {o['lag']:+.3f}")
        if len(o["lags"]) < 10:
            lines.append(f"  注意：只配到 {len(o['lags'])} 次，建議蓋住、放開各 10 次")
    return "\n".join(lines)


def main(argv=None) -> int:
    a = argparse.ArgumentParser(description="量 ToF、熱像相對於相機的延遲")
    a.add_argument("source", type=Path, help="資料集資料夾（錄的時候反覆蓋住、放開感測頭）")
    a.add_argument("--window", type=float, default=1.0, help="同一個動作在兩路之間最多差幾秒")
    a.add_argument("--calib", type=Path, default=CALIB_PATH, help="校正檔")
    a.add_argument("--write", action="store_true", help="把結果寫進校正檔的 latency_s")
    a = a.parse_args(argv)
    out = measure(signals(dataset.read(a.source, decode=False)), a.window)
    print(report(out))
    found = {k: out[k]["lag"] for k in ("tof", "thermal") if out[k]["lag"] is not None}
    if not found:
        return 1
    if a.write:
        calib = load_calib(a.calib)
        calib.latency_s.update({"rgb": 0.0, **{k: round(v, 4) for k, v in found.items()}})
        save_calib(calib, a.calib)
        print(f"已寫入 {a.calib} 的 latency_s：{calib.latency_s}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
