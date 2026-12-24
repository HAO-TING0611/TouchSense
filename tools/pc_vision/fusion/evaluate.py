"""用合成場景量融合的效果。python -X utf8 -m fusion.evaluate [--out 資料夾] [--no-png]

印出結果表；目標（完整流程在 150、300、600、1200 mm 的熱點中心誤差都不超過 1 個熱像格）沒達到時，結束代碼是 1。
同時把對照圖（相機｜不修正視差｜融合｜標準答案）存到 D:\\TouchSense\\fusion\\out\\。

名詞
  中心誤差   融合後「溫度高於 環境 + (最高 − 環境) ÷ 2」那一塊的重心，和標準答案裡熱物體輪廓的重心相差多少。
             單位：相機像素，以及熱像格（1 格 = 上下一格 = 110° ÷ 32 = 3.44°，在畫面中央約 33 像素；左右一格小一點，3.1°）。
  深度誤差   ToF 視野內每個像素 |融合深度 − 真實深度| 的平均（mm）和相對誤差的平均（%）。
  誤上色     融合溫度 ≥ 環境 + 10 ℃（顏色最濃），但那個像素真實溫度 < 環境 + 3 ℃，佔整張畫面的比例。
  漏上色     真實溫度 ≥ 環境 + 10 ℃，但融合後沒有溫度或 < 環境 + 3 ℃，佔真實熱區的比例
             （被前面的東西擋住、熱像儀看不到的部分也算在裡面）。
  只靠深度   逐像素深度對位，但放大時不看相機邊緣也不看深度邊緣（等於雙線性取樣）。
             完整流程會把熱區「吸」到物體輪廓上，一格以內的對位誤差在中心誤差上看不出來，所以另外列這一欄。
"""
from __future__ import annotations

import argparse
import math
import sys
import time
from pathlib import Path

import cv2
import numpy as np

from . import geometry as geo
from . import synth
from .calib import Calib
from .dataset import DATA_DIR
from .pipeline import Fusion, Result

TARGET_CELLS = 1.0
CUP_DISTANCES = (150, 300, 600, 1200)
RAW = {"unmix": False, "sigma_lum": 1e6, "sigma_depth": 1e6}       # 「只靠深度」：關掉所有邊緣引導


# ---------------------------------------------------------------- 執行
def run(scn: synth.Scenario, calib: Calib | None = None, mode: str = "overlay", **options) -> tuple[Fusion, list[Result], list[float]]:
    """把情境的事件依序餵給 Fusion。回傳 (Fusion、每張相機幀的結果、每次 render 花的毫秒)。"""
    fusion = Fusion(calib or scn.calib, (scn.truth_z.shape[2], scn.truth_z.shape[1]), **options)
    results, ms = [], []
    for ev in scn.events:
        if ev.kind == "rgb":
            t0 = time.perf_counter()
            results.append(fusion.render(ev.data, ev.t, mode))
            ms.append((time.perf_counter() - t0) * 1000)
        else:
            fusion.push(ev)
    return fusion, results, ms


def truth(scn: synth.Scenario, fusion: Fusion, k: int) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """第 k 張相機幀的標準答案 (Z、溫度、物體編號)。Fusion 有拉直畫面時，答案也跟著拉直。"""
    i = scn.truth_index(k)
    z, temp, obj = scn.truth_z[i], scn.truth_temp[i], scn.truth_obj[i]
    if fusion._undistort is not None:
        m1, m2 = fusion._undistort
        z, temp, obj = (cv2.remap(a, m1, m2, cv2.INTER_NEAREST) for a in (z, temp, obj))
    return z, temp, obj


# ---------------------------------------------------------------- 指標
def hot_mask(res: Result) -> np.ndarray | None:
    """融合結果裡的熱點：溫度高於環境和最高溫的中間值。最高溫只比環境高不到 2 ℃ 就當成沒有熱點。"""
    if res.ambient_c is None or not np.isfinite(res.temp_c).any():
        return None
    peak = float(np.nanmax(res.temp_c))
    if peak - res.ambient_c < 2.0:
        return None
    with np.errstate(invalid="ignore"):
        return res.temp_c >= res.ambient_c + 0.5 * (peak - res.ambient_c)


def centroid_error(res: Result, obj: np.ndarray, hot: int, fx: float) -> tuple[float, float]:
    """(像素, 熱像格)。找不到熱點是 (inf, inf)。"""
    mask = hot_mask(res)
    true = obj == hot
    if mask is None or not mask.any() or not true.any():
        return math.inf, math.inf
    ys, xs = np.nonzero(mask)
    ty, tx = np.nonzero(true)
    err = math.hypot(xs.mean() - tx.mean(), ys.mean() - ty.mean())
    return err, geo.pixels_to_cells(err, fx)


def tof_fov_mask(calib: Calib, K: np.ndarray, z: np.ndarray) -> np.ndarray:
    """哪些相機像素的真實位置落在 ToF 的 8×8 視野裡。"""
    h, w = z.shape
    xn, yn = geo.camera_rays(K, (w, h))
    p_t = geo.from_camera(calib.tof, np.stack([xn * z, yn * z, z], axis=-1))
    with np.errstate(invalid="ignore", divide="ignore"):
        return (np.isfinite(z) & (np.abs(p_t[..., 0] / p_t[..., 2]) <= math.tan(math.radians(calib.tof.fov_deg[0]) / 2))
                & (np.abs(p_t[..., 1] / p_t[..., 2]) <= math.tan(math.radians(calib.tof.fov_deg[1]) / 2)))


def depth_error(res: Result, z: np.ndarray, calib: Calib, K: np.ndarray) -> tuple[float, float]:
    """ToF 視野內的 (平均絕對誤差 mm, 平均相對誤差 %)。"""
    m = tof_fov_mask(calib, K, z) & np.isfinite(res.depth_mm)
    if not m.any():
        return math.nan, math.nan
    err = np.abs(res.depth_mm[m] - z[m])
    return float(err.mean()), float((err / z[m]).mean() * 100)


def color_errors(res: Result, temp_true: np.ndarray, ambient: float = synth.AMBIENT_C) -> tuple[float, float]:
    """(誤上色佔整張畫面 %, 漏上色佔真實熱區 %)。"""
    with np.errstate(invalid="ignore"):
        fused_hot = res.temp_c >= ambient + 10.0
        fused_cool = ~(res.temp_c >= ambient + 3.0)            # NaN 也算沒上色
    true_hot = temp_true >= ambient + 10.0
    false_hot = float((fused_hot & (temp_true < ambient + 3.0)).mean() * 100)
    missed = float((fused_cool & true_hot).sum() / max(1, true_hot.sum()) * 100)
    return false_hot, missed


# ---------------------------------------------------------------- 對照圖
def truth_overlay(fusion: Fusion, bgr: np.ndarray, temp_true: np.ndarray, obj: np.ndarray, frame: np.ndarray) -> np.ndarray:
    """理想的融合畫面：用真實溫度、同一套色盤和透明度上色，再畫出物體輪廓。"""
    if fusion._undistort is not None:
        bgr = cv2.remap(bgr, fusion._undistort[0], fusion._undistort[1], cv2.INTER_LINEAR)
    out = fusion._draw("overlay", bgr, None, temp_true.astype(np.float32), None, None, synth.AMBIENT_C, 1.0, frame)
    out[cv2.morphologyEx(obj, cv2.MORPH_GRADIENT, np.ones((3, 3), np.uint8)) > 0] = (255, 255, 255)
    return out


def label(img: np.ndarray, text: str) -> np.ndarray:
    out = img.copy()
    cv2.rectangle(out, (0, 0), (out.shape[1], 22), (0, 0, 0), -1)
    cv2.putText(out, text, (6, 16), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1, cv2.LINE_AA)
    return out


def usable_frames(scn: synth.Scenario) -> list[int]:
    """可以拿來評估的相機幀：熱物體完整在畫面裡（離畫面邊緣 40 像素以上）。靜止情境只取最後一張。"""
    n = sum(ev.kind == "rgb" for ev in scn.events)
    if not scn.moving:
        return [n - 1]
    h, w = scn.truth_obj.shape[1:]
    out = []
    for k in range(2, n):                                  # 前兩張還沒有熱像
        ys, xs = np.nonzero(scn.truth_obj[k] == scn.hot)
        if xs.size >= 2000 and xs.min() >= 40 and xs.max() < w - 40 and ys.min() >= 40 and ys.max() < h - 40:
            out.append(k)
    return out


def comparison(scn: synth.Scenario, **options) -> np.ndarray:
    """相機｜不修正視差｜融合｜標準答案，橫排成一張。移動的情境取熱物體最靠近畫面中央的那一幀。"""
    rgb = [ev for ev in scn.events if ev.kind == "rgb"]
    frames = usable_frames(scn)
    w = scn.truth_obj.shape[2]
    k = min(frames, key=lambda i: abs(np.nonzero(scn.truth_obj[scn.truth_index(i)] == scn.hot)[1].mean() - w / 2))
    fusion, full, _ = run(scn, **options)
    _, flat, _ = run(scn, depth_mode="inf", motion_comp=False, time_comp=False)
    _, temp, obj = truth(scn, fusion, k)
    ideal = truth_overlay(fusion, rgb[k].data, temp, obj, fusion._thermal[-1][1])
    camera = rgb[k].data if fusion._undistort is None else cv2.remap(rgb[k].data, *fusion._undistort, cv2.INTER_LINEAR)
    return np.hstack([label(camera, "camera"), label(flat[k].image, "no parallax / time correction"),
                      label(full[k].image, "fused"), label(ideal, "ground truth")])


# ---------------------------------------------------------------- 各情境
def eval_cup(z_mm: int, scn: synth.Scenario | None = None, only: tuple[str, ...] | None = None, **options) -> dict:
    """(a) 一個距離的結果：幾種做法的中心誤差 (像素, 格)、深度誤差、上色誤差，加上完整流程的其他指標。
    only：只跑哪幾種（"inf"、"fixed"、"raw"、"full"、"no_occ"、"nearest"）；None = 全部。"""
    scn = scn or synth.cup(z_mm)
    out = {"z": z_mm}
    variants = {"inf": {"depth_mode": "inf"}, "fixed": {"depth_mode": "fixed", "fixed_z_mm": 300.0}, "raw": dict(options, **RAW),
                "full": options, "no_occ": dict(options, occlusion=False), "nearest": dict(options, depth_fill="nearest")}
    for key, opts in variants.items():
        if only is not None and key not in only:
            continue
        fusion, results, ms = run(scn, **opts)
        res = results[-1]
        z, temp, obj = truth(scn, fusion, len(results) - 1)
        out[key] = centroid_error(res, obj, scn.hot, fusion.K[0, 0])
        out[key + "_depth"] = depth_error(res, z, scn.calib, fusion.K)
        out[key + "_color"] = color_errors(res, temp)
        if key == "full":
            out["peak"] = float(np.nanmax(res.temp_c)) if np.isfinite(res.temp_c).any() else math.nan
            out["true_peak"] = scn.temps[scn.hot]
            out["ms"] = ms[2:]
            out["timing"] = [r.timing_ms for r in results[2:]]
    return out


def eval_moving(scn: synth.Scenario) -> dict:
    """(c) 四種時間處理各自的中心誤差（熱像格）：平均、最大，以及誤上色、漏上色的平均。"""
    variants = {"都不做": {"time_comp": False, "motion_comp": False}, "只扣延遲": {"motion_comp": False},
                "只補位移": {"time_comp": False}, "扣延遲＋補位移": {}}
    out = {}
    for name, opts in variants.items():
        fusion, results, _ = run(scn, **opts)
        errs, false_hot, missed, ages = [], [], [], []
        for k in usable_frames(scn):
            _, temp, obj = truth(scn, fusion, k)
            errs.append(centroid_error(results[k], obj, scn.hot, fusion.K[0, 0])[1])
            f, m = color_errors(results[k], temp)
            false_hot.append(f), missed.append(m), ages.append(results[k].age_s["thermal"])
        out[name] = {"mean": float(np.mean(errs)), "max": float(np.max(errs)), "false_hot": float(np.mean(false_hot)),
                     "missed": float(np.mean(missed)), "frames": len(errs), "age": float(np.mean(ages))}
    return out


def miscalibrations() -> list[tuple[str, Calib]]:
    """(d) 實際的感測器和校正檔不一致的幾種情況：回傳 (說明, 產生資料用的「真實」校正)。"""
    out = []

    def add(name: str, change) -> None:
        c = Calib.nominal()
        change(c)
        out.append((name, c))

    add("完全一致", lambda c: None)
    add("熱像儀左右多轉 2°", lambda c: setattr(c.thermal, "R", geo.rotation(yaw_deg=2).tolist()))
    add("熱像儀上下多轉 2°", lambda c: setattr(c.thermal, "R", geo.rotation(pitch_deg=2).tolist()))
    add("熱像儀繞光軸轉 3°", lambda c: setattr(c.thermal, "R", geo.rotation(roll_deg=3).tolist()))
    add("熱像儀位置差 5 mm", lambda c: setattr(c.thermal, "t_mm", [-36.42, 14.24, 0.0]))
    add("熱像視角差 5%", lambda c: (setattr(c.thermal, "fx", c.thermal.fx * 1.05), setattr(c.thermal, "fy", c.thermal.fy * 1.05)))
    add("相機焦距差 5%", lambda c: (setattr(c.camera, "fx", c.camera.fx * 1.05), setattr(c.camera, "fy", c.camera.fy * 1.05)))
    add("ToF 其實是斜距", lambda c: setattr(c.tof, "radial", True))
    add("ToF 左右多轉 3°", lambda c: setattr(c.tof, "R", geo.rotation(yaw_deg=3).tolist()))
    return out


def eval_miscal(z_mm: int, true: Calib) -> dict:
    scn = synth.cup(z_mm, calib=Calib.nominal(), calib_true=true)
    out = {}
    for key, opts in (("full", {}), ("raw", RAW)):
        fusion, results, _ = run(scn, **opts)
        z, temp, obj = truth(scn, fusion, len(results) - 1)
        out[key] = centroid_error(results[-1], obj, scn.hot, fusion.K[0, 0])[1]
        if key == "full":
            out["false_hot"], out["missed"] = color_errors(results[-1], temp)
            out["depth"] = depth_error(results[-1], z, scn.calib, fusion.K)[1]
    return out


# ---------------------------------------------------------------- 主程式
def main() -> int:
    ap = argparse.ArgumentParser(description="用合成場景量融合的效果")
    ap.add_argument("--out", default=str(DATA_DIR / "out"), help="對照圖的資料夾")
    ap.add_argument("--no-png", action="store_true", help="不存對照圖")
    args = ap.parse_args()
    t_start = time.perf_counter()

    print("(a) 60 ℃ 的杯子（寬 80 mm）在 25 ℃ 的牆（1500 mm）前面")
    print("    熱點中心誤差：像素 / 熱像格")
    print(f"    {'距離':>6} | {'不修正視差':>13} | {'固定 300 mm':>13} | {'只靠深度':>13} | {'完整流程':>13} | {'完整、不查遮擋':>13}")
    cups = {z: eval_cup(z) for z in CUP_DISTANCES}
    for z, r in cups.items():
        cells = " | ".join(f"{r[k][0]:6.1f} / {r[k][1]:4.2f}" for k in ("inf", "fixed", "raw", "full", "no_occ"))
        print(f"    {z:5d} mm | {cells}")
    print("    完整流程的其他指標")
    print(f"    {'距離':>6} | {'深度誤差 mm / %':>16} | {'借最近的深度':>16} | {'最高溫 / 真實':>13} | {'誤上色 %':>8} | {'不查遮擋':>8} | {'漏上色 %':>8}")
    for z, r in cups.items():
        print(f"    {z:5d} mm | {r['full_depth'][0]:8.1f} / {r['full_depth'][1]:4.1f} | {r['nearest_depth'][0]:8.1f} / {r['nearest_depth'][1]:4.1f} | "
              f"{r['peak']:5.1f} / {r['true_peak']:4.1f} | {r['full_color'][0]:8.2f} | {r['no_occ_color'][0]:8.2f} | {r['full_color'][1]:8.1f}")
    worst = max(r["full"][1] for r in cups.values())
    passed = worst <= TARGET_CELLS

    print("\n(b) 桌上的雜物：冰罐子（230 mm）擋住熱杯子（450 mm）的一部分")
    scn = synth.clutter()
    print(f"    {'做法':<12} | {'深度誤差 mm / %':>16} | {'誤上色 %':>8} | {'漏上色 %':>8} | 相機看得到的熱杯子：沒有溫度 % / 被畫成冷的 %")
    for name, opts in (("完整流程", {}), ("不查遮擋", {"occlusion": False}), ("借最近的深度", {"depth_fill": "nearest"}), ("不修正視差", {"depth_mode": "inf"})):
        fusion, results, _ = run(scn, **opts)
        z, temp, obj = truth(scn, fusion, len(results) - 1)
        d = depth_error(results[-1], z, scn.calib, fusion.K)
        f, m = color_errors(results[-1], temp)
        t = results[-1].temp_c[obj == scn.hot]
        with np.errstate(invalid="ignore"):
            print(f"    {name:<12} | {d[0]:8.1f} / {d[1]:4.1f} | {f:8.2f} | {m:8.1f} | {np.isnan(t).mean() * 100:5.1f} / {(t < synth.AMBIENT_C - 3).mean() * 100:5.1f}")

    print("\n(c) 移動中：相機 10 幀/秒、ToF 15 Hz；延遲 相機 100、ToF 40、熱像 150 ms。熱點中心誤差（熱像格）")
    print(f"    {'情境':<8} | {'時間處理':<10} | {'平均':>5} | {'最大':>5} | {'誤上色 %':>8} | {'漏上色 %':>8} | 幀數、熱像平均舊了幾秒")
    for name in ("pan8", "pan4", "tilt8", "slide8"):
        for variant, r in eval_moving(synth.make(name)).items():
            print(f"    {name:<8} | {variant:<10} | {r['mean']:5.2f} | {r['max']:5.2f} | {r['false_hot']:8.2f} | {r['missed']:8.1f} | {r['frames']}、{r['age']:.2f}")

    print("\n(d) 校正檔和實際不一致時（杯子在 300 mm；Fusion 拿到的是 CAD 預設值）")
    print(f"    {'實際的感測器':<16} | {'完整流程 格':>10} | {'只靠深度 格':>10} | {'誤上色 %':>8} | {'漏上色 %':>8} | {'深度誤差 %':>9}")
    for name, true in miscalibrations():
        r = eval_miscal(300, true)
        print(f"    {name:<16} | {r['full']:10.2f} | {r['raw']:10.2f} | {r['false_hot']:8.2f} | {r['missed']:8.1f} | {r['depth']:9.1f}")

    print("\n(e) 比較難的情況（杯子的顏色、背景、位置）：完整流程和只靠深度的中心誤差")
    print(f"    {'情況':<10} | {'距離':>7} | {'完整流程 格':>10} | {'只靠深度 格':>10} | {'深度誤差 %':>9} | {'誤上色 %':>8} | {'漏上色 %':>8}")
    worst_hard = 0.0
    for case in synth.HARD_CASES:
        for z in (150, 300, 600):
            r = eval_cup(z, synth.hard(case, z), only=("raw", "full"))
            worst_hard = max(worst_hard, r["full"][1])
            print(f"    {case:<10} | {z:4d} mm | {r['full'][1]:10.2f} | {r['raw'][1]:10.2f} | {r['full_depth'][1]:9.1f} | {r['full_color'][0]:8.2f} | {r['full_color'][1]:8.1f}")

    ms = np.concatenate([r["ms"] for r in cups.values()])
    stages = {k: float(np.mean([t[k] for r in cups.values() for t in r["timing"] if k in t])) for k in cups[300]["timing"][0]}
    print(f"\n速度：640×480 每幀 render 平均 {ms.mean():.1f} ms（最慢 {ms.max():.1f} ms）= {1000 / ms.mean():.1f} 幀/秒")
    print("      各階段 ms：" + "、".join(f"{k} {v:.1f}" for k, v in stages.items()))

    if not args.no_png:
        out = Path(args.out)
        out.mkdir(parents=True, exist_ok=True)
        for name in synth.SCENARIOS:
            cv2.imwrite(str(out / f"compare_{name}.png"), comparison(synth.make(name)))
        print(f"\n對照圖（相機｜不修正視差｜融合｜標準答案）存在 {out}")

    print(f"\n目標：(a) 完整流程的中心誤差在四個距離都 ≤ {TARGET_CELLS:.0f} 格。最差 {worst:.2f} 格 → {'達成' if passed else '沒有達成'}"
          f"；(e) 最差 {worst_hard:.2f} 格（不列入目標）。全部花了 {time.perf_counter() - t_start:.0f} 秒")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
