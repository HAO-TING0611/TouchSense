"""ToF 的兩個檢查，資料可以來自資料集或即時連線（--live 位址）。

    python -m fusion.check_tof wall D:\\TouchSense\\fusion\\data\\wall --write     平牆測試：讀值是垂直距離還是斜距
    python -m fusion.check_tof probe --live 192.168.4.1                           逐區檢查：哪幾區變了、在畫面哪一邊

wall：正對一面平牆（30–100 cm）。四個角落的讀值和中央一樣 → 垂直距離（tof.radial = False）；
      角落比中央大，比值接近 1/cos(該區視線和光軸的夾角) → 斜距（True）。另外用 64 區擬合平面，順便算出牆歪了幾度。
probe：前幾秒當基準（這時不要擋），之後每秒印一次 8×8 的距離，* 是和基準差很多的區。
      拿卡片擋住一區、或把手從左邊伸進來，看變化的區是不是在該在的位置；相機和熱像的變化在哪一邊也一起印出來。
"""
from __future__ import annotations

import argparse
import sys
import warnings
from pathlib import Path
from typing import Iterable

import cv2
import numpy as np

from . import dataset
from .calib import TOF_N, Calib, Tof
from .calib_camera import CALIB_PATH, load_calib, save_calib
from .dataset import Event

CORNERS = ((0, 0), (0, 7), (7, 0), (7, 7))
CENTERS = ((3, 3), (3, 4), (4, 3), (4, 4))
FLAT_RMS = 0.02       # 平面擬合的相對殘差超過這個值，就不當它是一面平牆（選錯假設時約 3%）


def zone_rays(tof: Tof) -> tuple[np.ndarray, np.ndarray]:
    """每一區視線的 X/Z、Y/Z，各是 (8, 8)。"""
    x = (np.arange(TOF_N) - tof.cx) / tof.fx
    y = (np.arange(TOF_N) - tof.cy) / tof.fy
    return np.broadcast_to(x[None, :], (TOF_N, TOF_N)), np.broadcast_to(y[:, None], (TOF_N, TOF_N))


def zone_cos(tof: Tof) -> np.ndarray:
    """每一區視線和光軸夾角的 cos，(8, 8)。斜距 × cos = 垂直距離。"""
    x, y = zone_rays(tof)
    return 1.0 / np.sqrt(1.0 + x ** 2 + y ** 2)


def _quiet(f, *args, **kw):
    """整格都是 NaN 時 NumPy 會警告；這裡本來就要 NaN，不用印。"""
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", RuntimeWarning)
        return f(*args, **kw)


def median_grid(grids) -> np.ndarray:
    """幾幀合成一張：每區取有效讀值的中位數；有效的幀不到一半就當作無效（NaN）。"""
    g = np.asarray(grids, float).reshape(-1, TOF_N, TOF_N)
    valid = g > 0
    out = _quiet(np.nanmedian, np.where(valid, g, np.nan), axis=0)
    out[valid.mean(axis=0) < 0.5] = np.nan
    return out


def plane_fit(z: np.ndarray, tof: Tof) -> tuple[float, float, float]:
    """把每區的垂直距離 z 擬合成一個平面。回傳（相對殘差的 RMS, 平面和感測器的夾角 度, 光軸上的距離 mm）。

    平面 n · P = d 上，視線 (x, y, 1) 的 1/Z = (n · (x, y, 1)) / d，對 x、y 是線性的。
    """
    x, y = zone_rays(tof)
    ok = np.isfinite(z)
    A = np.column_stack([x[ok], y[ok], np.ones(ok.sum())])
    coef = np.linalg.lstsq(A, 1.0 / z[ok], rcond=None)[0]
    rms = float(np.sqrt(np.mean((z[ok] * (A @ coef) - 1.0) ** 2)))
    return rms, float(np.degrees(np.arctan2(np.hypot(coef[0], coef[1]), coef[2]))), float(1.0 / coef[2])


def wall_test(grids, tof: Tof) -> dict:
    """平牆測試。回傳的 radial：True 斜距、False 垂直距離、None 判斷不出來（why 說明原因）。"""
    grid = median_grid(grids)
    cos = zone_cos(tof)
    out = {"frames": len(np.asarray(grids).reshape(-1, TOF_N, TOF_N)), "valid": int(np.isfinite(grid).sum()), "grid": grid,
           "radial": None, "why": ""}
    corner, center = [grid[r, c] for r, c in CORNERS], [grid[r, c] for r, c in CENTERS]
    if out["valid"] < 32 or not np.isfinite(corner + center).all():
        out["why"] = "四個角落或中央有無效的區（牆太遠、太近或反光）"
        return out
    out["ratio"] = float(np.mean(corner) / np.mean(center))
    out["expected"] = float(np.mean([1 / cos[r, c] for r, c in CORNERS]) / np.mean([1 / cos[r, c] for r, c in CENTERS]))
    out["rms_perp"], out["tilt_deg"], out["distance_mm"] = plane_fit(grid, tof)          # 假設讀值是垂直距離
    out["rms_slant"], tilt, dist = plane_fit(grid * cos, tof)                             # 假設讀值是斜距
    score = (out["ratio"] - 1.0) / (out["expected"] - 1.0)                                # 0 = 垂直距離，1 = 斜距
    if score < 0.3 and out["rms_perp"] < min(out["rms_slant"], FLAT_RMS):
        out["radial"] = False
    elif score > 0.7 and out["rms_slant"] < min(out["rms_perp"], FLAT_RMS):
        out["radial"], out["tilt_deg"], out["distance_mm"] = True, tilt, dist
    else:
        out["why"] = "比值落在兩種情況中間，或兩種假設都擬合不成平面（牆不平、太斜，或畫面裡有別的東西）"
    return out


def wall_report(out: dict) -> str:
    lines = [format_grid(out["grid"]), f"{out['frames']} 幀，有效 {out['valid']}/64 區"]
    if "ratio" in out:
        lines += [f"角落 ÷ 中央 = {out['ratio']:.3f}（垂直距離應該是 1.000，斜距應該是 {out['expected']:.3f}）",
                  f"平面擬合的殘差：當成垂直距離 {out['rms_perp']:.1%}，當成斜距 {out['rms_slant']:.1%}",
                  f"牆在 {out['distance_mm']:.0f} mm，和感測器差 {out['tilt_deg']:.1f}°"]
        if out["tilt_deg"] > 15:
            lines.append("注意：牆歪超過 15°，盡量正對牆再量一次")
        if not 200 <= out["distance_mm"] <= 1500:
            lines.append("注意：建議離牆 30–100 cm")
    if out["frames"] < 10:
        lines.append("注意：不到 10 幀，雜訊可能蓋過差異")
    lines.append({True: "結論：讀值是斜距（tof.radial = True）", False: "結論：讀值是垂直距離（tof.radial = False）",
                  None: f"結論：判斷不出來。{out['why']}"}[out["radial"]])
    return "\n".join(lines)


# ---------------------------------------------------------------- 逐區檢查
def changed(base: np.ndarray, grid: np.ndarray, min_mm: float = 50.0, min_frac: float = 0.15) -> np.ndarray:
    """哪幾區和基準差很多：差超過 min_mm 而且超過基準的 min_frac，或有效變無效、無效變有效。"""
    both = np.isfinite(base) & np.isfinite(grid)
    diff = np.abs(np.where(both, grid - base, 0.0))
    return (both & (diff > np.maximum(min_mm, min_frac * np.where(both, base, 0.0)))) | (np.isfinite(base) != np.isfinite(grid))


def format_grid(grid: np.ndarray, mask: np.ndarray | None = None) -> str:
    """8×8 的距離（mm），上面那一列是畫面上方。無效印 ----，mask 為真的區後面加 *。"""
    rows = []
    for r in range(TOF_N):
        cells = []
        for c in range(TOF_N):
            text = f"{grid[r, c]:5.0f}" if np.isfinite(grid[r, c]) else " ----"
            cells.append(text + ("*" if mask is not None and mask[r, c] else " "))
        rows.append("".join(cells))
    return "\n".join(rows)


def where(x: float, y: float) -> str:
    """畫面位置的說法：左上、右、下、中央……。x、y 是 0–1（左上角是 0, 0）。"""
    return ("左" if x < 1 / 3 else "右" if x > 2 / 3 else "") + ("上" if y < 1 / 3 else "下" if y > 2 / 3 else "") or "中央"


def centroid(mask: np.ndarray) -> tuple[float, float] | None:
    """mask 為真的格子的重心，換成 0–1 的畫面位置（格子中心）。"""
    rows, cols = np.nonzero(mask)
    if not len(rows):
        return None
    return float((cols.mean() + 0.5) / mask.shape[1]), float((rows.mean() + 0.5) / mask.shape[0])


def zone_to_camera(calib: Calib, col: float, row: float, dist_mm: float) -> tuple[float, float]:
    """ToF 的 (col, row) 那一區量到 dist_mm 時，對到相機畫面的哪個像素（不含相機畸變）。"""
    tof = calib.tof
    ray = np.array([(col - tof.cx) / tof.fx, (row - tof.cy) / tof.fy, 1.0])
    z = dist_mm / np.linalg.norm(ray) if tof.radial else dist_mm
    p = calib.camera.K() @ (np.asarray(tof.R, float) @ (z * ray) + np.asarray(tof.t_mm, float))
    return float(p[0] / p[2]), float(p[1] / p[2])


def _small_gray(ev: Event) -> np.ndarray | None:
    """相機幀縮成 32×24 的灰階；ev.data 可以是 JPEG 位元組或解好的影像。解不開回傳 None。"""
    image = cv2.imdecode(ev.data, cv2.IMREAD_REDUCED_GRAYSCALE_8) if ev.data.ndim == 1 else cv2.cvtColor(ev.data, cv2.COLOR_BGR2GRAY)
    return None if image is None else cv2.resize(image, (32, 24), interpolation=cv2.INTER_AREA).astype(np.float32)


def probe(events: Iterable[Event], calib: Calib, baseline_s: float = 2.0, every: float = 1.0, log=print) -> int:
    """逐區檢查。回傳印了幾段。events 可以是 dataset.read(...) 或 LiveSource。"""
    start = edge = None
    acc: dict[str, list] = {"tof": [], "thermal": [], "rgb": []}
    base, printed = None, 0

    def flush():
        nonlocal base, printed
        now = {"tof": median_grid(acc["tof"]) if acc["tof"] else None,
               "thermal": _quiet(np.nanmean, acc["thermal"], axis=0) if acc["thermal"] else None,
               "rgb": np.mean(acc["rgb"], axis=0) if acc["rgb"] else None}
        for v in acc.values():
            v.clear()
        if base is None:
            base = now
            if base["tof"] is None:
                log("基準期間沒有收到 ToF")
            else:
                log("基準（之後和這張比）：\n" + format_grid(base["tof"]))
            return
        lines, any_change = [], False
        if now["tof"] is not None and base["tof"] is not None and (mask := changed(base["tof"], now["tof"])).any():
            any_change = True
            # 有東西伸進來的時候看「變近」的區（原本量不到、現在量得到也算）；沒有變近的才看全部
            closer = mask & (np.nan_to_num(now["tof"], nan=np.inf) < np.nan_to_num(base["tof"], nan=np.inf))
            focus = closer if closer.any() else mask
            rows, cols = np.nonzero(focus)
            lines += [format_grid(now["tof"], mask),
                      f"  ToF {'變近' if closer.any() else '變了'} {focus.sum()} 區，集中在畫面{where(*centroid(focus))}（欄 {cols.mean():.1f}、列 {rows.mean():.1f}）"
                      + (f"；另外 {mask.sum() - focus.sum()} 區變遠或量不到" if mask.sum() > focus.sum() else "")]
            if np.isfinite(now["tof"][focus]).any():
                dist = float(np.nanmedian(now["tof"][focus]))
                u, v = zone_to_camera(calib, cols.mean(), rows.mean(), dist)
                w, h = calib.camera.size
                lines.append(f"  照校正檔，{dist:.0f} mm 的這幾區對到相機畫面 ({u:.0f}, {v:.0f})" + ("" if 0 <= u < w and 0 <= v < h else "，在畫面外"))
        else:
            lines.append("  ToF 沒有變化")
        for kind, name, limit in (("rgb", "相機", 30.0), ("thermal", "熱像", 2.0)):
            if now[kind] is None or base[kind] is None:
                continue
            diff = now[kind] - base[kind]
            warm = kind == "thermal" and bool((diff > limit).any())            # 熱像優先看變熱的地方（手是熱的）
            c = centroid(diff > limit if warm else np.abs(diff) > limit)
            any_change = any_change or c is not None
            lines.append(f"  {name}{'變熱的地方' if warm else '的變化'}" + (f"集中在畫面{where(*c)}（{c[0]:.2f}, {c[1]:.2f}）" if c else "不明顯"))
        if any_change:
            printed += 1
            log(f"{edge - start:5.1f} s\n" + "\n".join(lines))

    for ev in events:
        if start is None:
            start, edge = ev.t, ev.t + baseline_s
        while ev.t >= edge:
            flush()
            edge += every
        data = _small_gray(ev) if ev.kind == "rgb" else ev.data
        if data is not None:
            acc[ev.kind].append(data)
    if start is not None:
        flush()
    return printed


# ---------------------------------------------------------------- 主程式
def _events(a, decode: bool = False):
    """資料來源：資料集，或即時連線（--seconds 秒後結束，沒給就到 Ctrl+C）。"""
    if not a.live:
        yield from dataset.read(a.source, decode=decode)
        return
    from .live import LiveSource, now
    with LiveSource(a.live, decode=decode, keep_all=True) as src:
        end = None if a.seconds is None else now() + a.seconds
        try:
            while end is None or now() < end:
                ev = src.get(0.2)
                if ev is not None:
                    yield ev
        except KeyboardInterrupt:
            pass


def main(argv=None) -> int:
    a = argparse.ArgumentParser(description="ToF 檢查：平牆測試、逐區檢查")
    a.add_argument("mode", choices=("wall", "probe"))
    a.add_argument("source", nargs="?", type=Path, help="資料集資料夾")
    a.add_argument("--live", metavar="位址", help="不用資料集，直接連手套")
    a.add_argument("--seconds", type=float, help="--live 時收幾秒（wall 預設 5 秒；probe 預設到按 Ctrl+C）")
    a.add_argument("--baseline-s", type=float, default=2.0, help="probe：開頭幾秒當基準")
    a.add_argument("--every", type=float, default=1.0, help="probe：每幾秒印一次")
    a.add_argument("--calib", type=Path, default=CALIB_PATH, help="校正檔")
    a.add_argument("--write", action="store_true", help="wall：把結論寫進校正檔的 tof.radial")
    parser, a = a, a.parse_args(argv)
    if bool(a.live) == bool(a.source):
        parser.error("資料集和 --live 要給其中一個")
    calib = load_calib(a.calib)

    if a.mode == "probe":
        print(f"前 {a.baseline_s:g} 秒是基準，這段時間不要擋住感測頭")
        try:
            n = probe(_events(a), calib, a.baseline_s, a.every)
        except KeyboardInterrupt:
            return 0
        print(f"共 {n} 段有變化")
        return 0

    if a.live and a.seconds is None:
        a.seconds = 5.0
    grids = [ev.data for ev in _events(a) if ev.kind == "tof"]
    if not grids:
        print("沒有 ToF 資料")
        return 1
    out = wall_test(grids, calib.tof)
    print(wall_report(out))
    if out["radial"] is None:
        return 1
    if a.write:
        calib.tof.radial = out["radial"]
        save_calib(calib, a.calib)
        print(f"已寫入 {a.calib} 的 tof.radial")
    return 0


if __name__ == "__main__":
    sys.exit(main())
