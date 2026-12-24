"""把電腦版融合在合成情境上的輸入、中間結果、最後結果和標準答案匯出，給 App 的 Kotlin 版當對照（golden data）。

用法（在 tools\\pc_vision 底下）：
  python -X utf8 -m fusion.export_golden                 寫到 app\\src\\test\\resources\\fusion\\
  python -X utf8 -m fusion.export_golden --out 資料夾 cup_300 pan8

每個情境一個 <名稱>.bin.gz。Kotlin 端的讀法在 app\\src\\test\\java\\edu\\saihs\\touchsense\\fusion\\Golden.kt。
這支程式只讀 fusion 的其他模組，不改它們；中間結果是在呼叫的地方攔下來的。

檔案格式（gzip 裡面，一律 little-endian）
  "TSG1"、u32 筆數，接著每一筆：u16 名稱長度、名稱（UTF-8）、u8 型別（0 u8、1 i16、2 u16、3 i32、4 f32、5 f64）、
  u8 維度數、每一維 u32、資料。名稱 "meta" 那一筆是 UTF-8 的 JSON。

內容
  輸入      ev_kind（0 相機、1 ToF、2 熱像）、ev_t（收到的時間）、ev_index（各自的第幾筆）、
            gray（相機幀的灰階，cv2.cvtColor 的結果）、gray_of（第幾張相機幀 → gray 的索引，−1 = 沒附）、
            lum_low_all（每張相機幀的低解析度亮度）、tof（mm）、thermal_c100（℃ × 100，和手套送的一樣）
            靜止的情境只附最後兩張相機幀的灰階；前面幾張只影響相機位移的累積，有 lum_low_all 就夠了。
  中間結果  f<k>_ 開頭，k 是第幾張相機幀：lum_low、tof_z、tof_ok、thermal、inv_low、conf_low、extrap_low、inv_pick、
            code_low、reg_temp、reg_visible、reg_inside、reg_mixed、tc_low（溫度 × 權重）、c_low、occ_low、temp_pick
  最後結果  f<k>_depth8（深度 mm × 8，u16，0 = 不知道）、f<k>_temp100（℃ × 100，i16，-32768 = 沒有）、f<k>_occluded
  畫面      rgb、img_overlay、img_thermal、img_depth、img_edges（thermal 模式疊的 Canny 邊緣）、img_extrap、
            pal_iron、pal_turbo（兩個色盤）。只有 IMAGES 裡的情境才有；顏色都是 RGB 順序
  標準答案  truth_obj（每張要評估的相機幀）、truth_z（mm，u16，0 = 沒打到）；溫度由 meta 的 temps 查物體編號
  meta      校正、選項、要評估的幀、電腦版在同一份輸入上量到的指標（定義見 evaluate.py）、相位相關的結果
"""
from __future__ import annotations

import argparse
import gzip
import json
import math
import struct
import sys
import zlib
from pathlib import Path

import cv2
import numpy as np

from . import depth as depth_mod
from . import evaluate, pipeline, synth
from .calib import Calib
from .dataset import Event, thermal_from_c100, thermal_to_c100
from .pipeline import Fusion
from .thermal import depth_code

OUT_DIR = Path(__file__).resolve().parents[3] / "app" / "src" / "test" / "resources" / "fusion"
SCENARIOS = ("cup_150", "cup_300", "cup_600", "cup_1200", "clutter", "pan8", "lens")
LENS_DIST = [-0.25, 0.08, 0.001, -0.001, 0.0]   # "lens" 情境：cup_300 加上鏡頭畸變（k1、k2、p1、p2、k3）
IMAGES = ("cup_300", "clutter")            # 這幾個情境另外附相機畫面和三種模式的輸出
MAX_FULL_FRAMES = 3                         # 移動的情境最多幾張相機幀附全解析度的結果
_TYPES = {np.dtype(np.uint8): 0, np.dtype(np.int16): 1, np.dtype(np.uint16): 2, np.dtype(np.int32): 3,
          np.dtype(np.float32): 4, np.dtype(np.float64): 5}


# ---------------------------------------------------------------- 檔案
def pack(entries: dict[str, np.ndarray]) -> bytes:
    out = [b"TSG1", struct.pack("<I", len(entries))]
    for name, a in entries.items():
        a = np.ascontiguousarray(a)
        if a.dtype == bool:
            a = a.astype(np.uint8)
        raw = name.encode("utf-8")
        out.append(struct.pack("<H", len(raw)) + raw + struct.pack("<BB", _TYPES[a.dtype], a.ndim))
        out.append(struct.pack(f"<{a.ndim}I", *a.shape))
        out.append(a.astype(a.dtype.newbyteorder("<"), copy=False).tobytes())
    return gzip.compress(b"".join(out), 9, mtime=0)


def crc(a: np.ndarray) -> int:
    return zlib.crc32(np.ascontiguousarray(a).tobytes())


# ---------------------------------------------------------------- 執行並攔下中間結果
def c100_events(scn: synth.Scenario) -> list[Event]:
    """要交給兩邊的事件：熱像先換成 ℃ × 100 再換回來（和手套送的、資料集存的一樣）。"""
    return [Event("thermal", e.t, thermal_from_c100(thermal_to_c100(e.data))) if e.kind == "thermal" else e for e in scn.events]


def run_tapped(events: list[Event], calib, size, **options):
    """和 evaluate.run 一樣把事件餵給 Fusion，另外記下每張相機幀的中間結果。回傳 (Fusion、[Result]、[中間結果]、[相位相關])。"""
    fusion = Fusion(calib, size, **options)
    cur: dict = {}
    shifts: list = []
    orig_build, orig_register, orig_up, orig_phase = depth_mod.build, pipeline.register, fusion.up.run, cv2.phaseCorrelate

    def build(*a, **k):
        cur["build"] = orig_build(*a, **k)
        return cur["build"]

    def register(*a, **k):
        out = orig_register(*a, **k)
        cur["register"] = tuple(x.copy() for x in out)
        cur["inv_pick"] = a[2].copy()
        return out

    def up(layers, guides):
        out = orig_up(layers, guides)
        cur.setdefault("up", []).append(([np.array(x, copy=True) for x in layers], [g[1].copy() for g in guides], [g[0] for g in guides]))
        return out

    def phase(a, b, *rest):
        out = orig_phase(a, b, *rest)
        shifts.append([float(out[0][0]), float(out[0][1]), float(out[1])])
        return out

    depth_mod.build, pipeline.register, fusion.up.run, cv2.phaseCorrelate = build, register, up, phase
    results, taps = [], []
    try:
        for ev in events:
            if ev.kind != "rgb":
                fusion.push(ev)
                continue
            cur.clear()
            n_shift = len(shifts)
            res = fusion.render(ev.data, ev.t, "overlay")
            t_cam = fusion._sample_time("rgb", ev.t)
            tof, th = fusion._latest(fusion._tof, t_cam), fusion._latest(fusion._thermal, t_cam)
            tap = {"t_cam": t_cam, "shift": shifts[n_shift] if len(shifts) > n_shift else None,
                   "track": [float(v) for v in fusion._track[-1]]}
            if tof is not None:
                tap["tof_z"], tap["tof_ok"] = tof[1].astype(np.float32), tof[2]
            if th is not None:
                tap["thermal"] = th[1].astype(np.float32)
            if "build" in cur:
                tap["inv_low"], tap["conf_low"], tap["extrap_low"] = cur["build"]
            ups = cur.get("up", [])
            if ups:
                tap["lum_low"], tap["guide"] = ups[0][1][0], ups[0][2][0]
            if "register" in cur:
                tap["reg_temp"], tap["reg_visible"], tap["reg_inside"], tap["reg_mixed"] = cur["register"]
                tap["inv_pick"] = cur["inv_pick"]
                layers, low_guides, _ = ups[-1]                      # 最後一次 up.run 是熱像放大
                tap["tc_low"], tap["c_low"], tap["occ_low"] = layers[0], layers[1], layers[2]
                if len(low_guides) > 1:
                    tap["code_low"] = low_guides[1]
                tap["temp_pick"] = res.temp_c[np.ix_(*fusion._pick)]
            results.append(res)
            taps.append(tap)
    finally:
        depth_mod.build, pipeline.register, cv2.phaseCorrelate = orig_build, orig_register, orig_phase
    return fusion, results, taps, shifts


def metrics(scn: synth.Scenario, fusion: Fusion, res, obj: np.ndarray, z_true: np.ndarray) -> dict:
    """和 evaluate 相同的指標，標準答案用匯出的那一份（Z 已經四捨五入到 mm）。"""
    temp_true = np.asarray(scn.temps + [synth.AMBIENT_C], np.float32)[np.minimum(obj, len(scn.temps))]
    px, cells = evaluate.centroid_error(res, obj, scn.hot, fusion.K[0, 0])
    mm, pct = evaluate.depth_error(res, z_true, scn.calib, fusion.K)
    false_hot, missed = evaluate.color_errors(res, temp_true)
    peak = float(np.nanmax(res.temp_c)) if np.isfinite(res.temp_c).any() else math.nan
    return {"centroid_px": px, "centroid_cells": cells, "depth_mm": mm, "depth_pct": pct, "false_hot_pct": false_hot,
            "missed_pct": missed, "peak_c": peak, "ambient_c": res.ambient_c, "age_tof": res.age_s["tof"],
            "age_thermal": res.age_s["thermal"]}


# ---------------------------------------------------------------- 一個情境
def make(name: str) -> synth.Scenario:
    if name != "lens":
        return synth.make(name)
    calib = Calib.nominal()
    calib.camera.dist = list(LENS_DIST)
    return synth.cup(300.0, calib=calib, calib_true=calib, name="lens")


def distortion_samples(calib: Calib, size) -> list:
    """幾個點的畸變對照：[拉直後的像素 x、y、相機實際的像素 x、y]，由 cv2.projectPoints 算出。"""
    K = calib.camera.K(size)
    pts = np.array([[0, 0], [100, 50], [320, 240], [639, 0], [500, 400], [20, 470], [639, 479]], np.float64)
    rays = np.stack([(pts[:, 0] - K[0, 2]) / K[0, 0], (pts[:, 1] - K[1, 2]) / K[1, 1], np.ones(len(pts))], axis=-1)
    out, _ = cv2.projectPoints(rays.reshape(-1, 1, 3), np.zeros(3), np.zeros(3), K, np.asarray(calib.camera.dist, np.float64))
    return [[float(a), float(b), float(c), float(d)] for (a, b), (c, d) in zip(pts, out.reshape(-1, 2))]


def export(name: str) -> tuple[bytes, dict]:
    scn = make(name)
    size = (scn.truth_z.shape[2], scn.truth_z.shape[1])
    events = c100_events(scn)
    fusion, results, taps, shifts = run_tapped(events, scn.calib, size)
    n_rgb = len(results)
    with_gray = list(range(n_rgb)) if scn.moving else [n_rgb - 2, n_rgb - 1]

    usable = evaluate.usable_frames(scn)                              # 要評估的相機幀
    spread = [usable[i] for i in sorted({0, len(usable) // 2, len(usable) - 1})][:MAX_FULL_FRAMES]

    ent: dict[str, np.ndarray] = {}
    kinds = {"rgb": 0, "tof": 1, "thermal": 2}
    counts = {"rgb": 0, "tof": 0, "thermal": 0}
    ev_index = []
    for e in events:
        ev_index.append(counts[e.kind])
        counts[e.kind] += 1
    ent["ev_kind"] = np.asarray([kinds[e.kind] for e in events], np.uint8)
    ent["ev_t"] = np.asarray([e.t for e in events], np.float64)
    ent["ev_index"] = np.asarray(ev_index, np.int32)
    rgb = [e for e in events if e.kind == "rgb"]
    ent["gray"] = np.stack([cv2.cvtColor(rgb[k].data, cv2.COLOR_BGR2GRAY) for k in with_gray])
    ent["gray_of"] = np.asarray([with_gray.index(k) if k in with_gray else -1 for k in range(n_rgb)], np.int32)
    ent["lum_low_all"] = np.stack([t["lum_low"] for t in taps])
    # 相位相關的對照：管線裡 cv2.phaseCorrelate 會把輸入原地乘上 window，下一幀拿到的「上一張」已經被乘過一次；
    # 這裡另外用沒被動過的副本算一次，當成位移估計本身的標準答案
    hann = cv2.createHanningWindow(fusion.low, cv2.CV_32F)
    clean = [None]
    for a, b in zip(ent["lum_low_all"][:-1], ent["lum_low_all"][1:]):
        (dx, dy), response = cv2.phaseCorrelate(a.astype(np.float32), b.astype(np.float32), hann.copy())
        clean.append([float(dx), float(dy), float(response)])
    ent["tof"] = np.stack([e.data.reshape(-1) for e in events if e.kind == "tof"]).astype(np.uint16)
    ent["thermal_c100"] = np.asarray([thermal_to_c100(e.data) for e in events if e.kind == "thermal"], np.int16)

    frames = []
    truth_obj, truth_z = [], []
    raw = no_motion = None
    same = synth.Scenario(scn.name, events, scn.calib, scn.calib_true, scn.truth_z, scn.truth_temp, scn.truth_obj,
                          scn.objects, scn.temps, scn.hot, scn.moving)
    if scn.moving:
        _, no_motion, _ = evaluate.run(same, motion_comp=False)
    else:
        _, raw, _ = evaluate.run(same, **evaluate.RAW)
    for k_local in usable:
        res, tap = results[k_local], taps[k_local]
        z, _, obj = evaluate.truth(scn, fusion, k_local)             # 有畸變時，標準答案也跟著拉直
        z16 = np.where(np.isnan(z), 0, np.clip(np.round(z), 0, 65535)).astype(np.uint16)
        z_true = np.where(z16 > 0, z16.astype(np.float32), np.nan)
        truth_obj.append(obj), truth_z.append(z16)
        o = fusion.opt
        info = {"rgb": k_local, "full": k_local in spread, "pc": metrics(scn, fusion, res, obj, z_true), "guide_crc": crc(tap["guide"]),
                "fade": float(np.clip(1 - (res.age_s["thermal"] - o.fade_start_s) / (o.fade_end_s - o.fade_start_s), 0, 1))}
        if raw is not None:
            info["pc_raw"] = metrics(scn, fusion, raw[k_local], obj, z_true)
        if no_motion is not None:
            info["pc_no_motion"] = metrics(scn, fusion, no_motion[k_local], obj, z_true)
        p = f"f{k_local}_"
        for key in ("lum_low", "tof_z", "tof_ok", "thermal", "inv_low", "conf_low", "extrap_low", "inv_pick", "code_low", "reg_temp",
                    "reg_visible", "reg_inside", "reg_mixed", "tc_low", "c_low", "occ_low", "temp_pick"):
            if key in tap:
                ent[p + key] = tap[key]
        if info["full"]:
            ent[p + "depth8"] = np.where(np.isnan(res.depth_mm), 0, np.clip(np.round(res.depth_mm * 8.0), 0, 65535)).astype(np.uint16)
            ent[p + "temp100"] = np.where(np.isnan(res.temp_c), -32768, np.clip(np.round(res.temp_c * 100.0), -32767, 32767)).astype(np.int16)
            ent[p + "occluded"] = res.occluded
        frames.append(info)
    ent["truth_obj"] = np.stack(truth_obj)
    ent["truth_z"] = np.stack(truth_z)

    if name in IMAGES:                                                # 三種模式的畫面：用同一個 Fusion 的狀態重畫最後一張
        last = rgb[-1]
        res = results[-1]
        frame = taps[-1]["thermal"]                                   # 那一幀用到的熱像（之後才收到的不算）
        gray = cv2.cvtColor(last.data, cv2.COLOR_BGR2GRAY)
        with np.errstate(divide="ignore"):
            inv = np.where(np.isfinite(res.depth_mm), 1.0 / res.depth_mm, 0.0).astype(np.float32)
        fade = frames[-1]["fade"]
        ent["rgb"] = np.ascontiguousarray(last.data[..., ::-1])
        for mode in ("overlay", "thermal", "depth"):
            img = fusion._draw(mode, last.data, gray, res.temp_c, inv, res.extrapolated, res.ambient_c, fade, frame)
            ent[f"img_{mode}"] = np.ascontiguousarray(img[..., ::-1])
        ent["img_edges"] = (cv2.Canny(gray, 40, 120) > 0)             # thermal 模式疊的邊緣（App 的做法不同，比對時要避開）
        ent["img_extrap"] = res.extrapolated
        ent["pal_iron"] = np.ascontiguousarray(fusion._palette[:, 0, ::-1])                       # 兩個色盤，RGB
        ent["pal_turbo"] = np.ascontiguousarray(cv2.applyColorMap(np.arange(256, dtype=np.uint8).reshape(-1, 1), cv2.COLORMAP_TURBO)[:, 0, ::-1])

    meta = {
        "name": name, "notes": scn.notes, "size": list(size), "moving": scn.moving, "calib": scn.calib.to_dict(),
        "hot": scn.hot, "temps": scn.temps, "ambient_true": synth.AMBIENT_C, "frames": frames,
        "shifts": [t["shift"] for t in taps], "shifts_clean": clean, "tracks": [t["track"] for t in taps],
        "t_cam": [t["t_cam"] for t in taps],
        "opencv": cv2.__version__, "numpy": np.__version__,
    }
    if name == "lens":
        meta["distortion"] = distortion_samples(scn.calib, size)
    ent["meta"] = np.frombuffer(json.dumps(_finite(meta), ensure_ascii=False, allow_nan=False, default=_json).encode("utf-8"), np.uint8)
    return pack(ent), meta


def _json(v):
    if isinstance(v, (np.floating, np.integer)):
        return v.item()
    raise TypeError(type(v))


def _finite(o):
    """JSON 不能有 inf、NaN（找不到熱點時的中心誤差是 inf）：換成 None。"""
    if isinstance(o, dict):
        return {k: _finite(v) for k, v in o.items()}
    if isinstance(o, list):
        return [_finite(v) for v in o]
    if isinstance(o, (float, np.floating)) and not math.isfinite(o):
        return None
    return o


def main() -> int:
    ap = argparse.ArgumentParser(description="匯出給 App 單元測試用的對照資料")
    ap.add_argument("names", nargs="*", help=f"情境名稱；不給就是 {'、'.join(SCENARIOS)}")
    ap.add_argument("--out", default=str(OUT_DIR), help="輸出資料夾")
    args = ap.parse_args()
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    total = 0
    for name in args.names or SCENARIOS:
        blob, meta = export(name)
        (out / f"{name}.bin.gz").write_bytes(blob)
        total += len(blob)
        f = meta["frames"]
        cells = [x["pc"]["centroid_cells"] for x in f]
        print(f"{name}：{len(blob) / 1024:.0f} KB，評估 {len(f)} 張相機幀，中心誤差 {min(cells):.3f}–{max(cells):.3f} 格，"
              f"深度誤差 {f[-1]['pc']['depth_pct']:.2f}%")
    print(f"共 {total / 1024 / 1024:.2f} MB → {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
