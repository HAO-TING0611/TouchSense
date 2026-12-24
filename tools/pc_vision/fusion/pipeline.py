"""融合主流程：相機 + 8×8 距離 + 32×24 熱像 → 對位好的深度圖、溫度圖和疊色畫面。

用法：
  fusion = Fusion(Calib.load(...))            # 或 Calib.nominal()
  for ev in 事件:                              # dataset.read()、synth、live 都給同一種 Event
      if ev.kind == "rgb":
          result = fusion.render(ev.data, ev.t, mode="overlay")
      else:
          fusion.push(ev)

每一幀的步驟和公式見 ALGORITHM.md。這裡只用 NumPy 和 OpenCV。
"""
from __future__ import annotations

import math
import time
from collections import deque
from dataclasses import dataclass, field, fields

import cv2
import numpy as np

from . import depth as depth_map
from . import geometry as geo
from .calib import Calib
from .dataset import Event
from .filters import JointUpsampler, TofFilter, ThermalFilter, range_lut
from .thermal import depth_code, iron_lut, register

MODES = ("overlay", "thermal", "depth", "rgb")


@dataclass
class Options:
    low_scale: int = 8               # 低解析度深度圖 = 畫面 ÷ 8（640×480 → 80×60）
    depth_mode: str = "full"         # "full" 逐像素深度；"fixed" 整張用 fixed_z_mm；"inf" 不修正視差（Z = ∞）
    fixed_z_mm: float = 300.0
    far_mm: float = 4000.0           # 沒有距離資料的地方當成這麼遠
    edge_ratio: float = 1.2          # 三角形頂點深度 最大 ÷ 最小 超過這個值就不畫
    planar: float = 0.15             # 連續三格的 1/Z 二次差在這個比例內就當成同一個斜面（0 = 不判斷）
    depth_fill: str = "guided"       # 補洞："guided" 依相機亮度、"nearest" 借最近的
    tau_fill: float = 8.0            # 補洞時相鄰像素亮度差在這以內才算同一個表面（灰階）
    jbu_radius: int = 1              # 邊緣引導放大取 (2r+1)² 個低解析度樣本
    jbu_sigma_s: float = 1.0         # 位置的 σ（低解析度的格）
    sigma_lum: float = 12.0          # 亮度的 σ（灰階）
    sigma_depth: float = 0.08        # 深度的 σ（相對距離），只用在熱像放大
    guide_blur: float = 1.0          # 引導用的亮度先做這個 σ 的模糊（壓掉 JPEG 雜訊和細花紋）
    occlusion: bool = True
    occl_tol: float = 0.15           # 遮擋檢查的相對容許值
    unmix: bool = True               # 混到兩個表面的熱像格改用旁邊同一個表面的值
    unmix_radius: int = 5            # 往旁邊找多遠（低解析度的格；5 格約 1.2 個熱像格）
    mixed_weight: float = 0.05       # 混到的熱像格的權重（沒混到的是 1）
    time_comp: bool = True           # 收到的時間減掉 latency_s 再配對
    motion_comp: bool = True         # 用相機前後幀的整體位移補償舊的 ToF、熱像
    tof_sigma_mm: float = 4.0
    tof_sigma_rel: float = 0.015
    tof_speed_mm_s: float = 150.0
    thermal_alpha: float = 0.5       # 熱像指數平均裡新值的比例
    alpha_lo_c: float = 3.0          # 和環境溫度差這麼多才開始上色
    alpha_hi_c: float = 10.0         # 差到這裡顏色最濃
    alpha_max: float = 0.8
    fade_start_s: float = 0.5        # 熱像舊到這個秒數開始變淡
    fade_end_s: float = 2.0          # 舊到這裡完全不上色


@dataclass
class Result:
    image: np.ndarray                # (高, 寬, 3) uint8 BGR
    depth_mm: np.ndarray             # (高, 寬) float32，NaN = 不知道
    temp_c: np.ndarray               # (高, 寬) float32，NaN = 不知道或被擋住
    occluded: np.ndarray             # (高, 寬) bool：熱像儀看不到這個相機像素（被前面的東西擋住）
    age_s: dict                      # {"tof": 秒, "thermal": 秒}：用到的資料比相機幀舊多少；沒有資料是 None
    extrapolated: np.ndarray | None = None   # (高, 寬) bool：ToF 視野外，深度是借來的
    ambient_c: float | None = None           # 環境溫度（整張熱像的中位數）
    timing_ms: dict = field(default_factory=dict)


class Fusion:
    def __init__(self, calib: Calib, size: tuple[int, int] = (640, 480), **options):
        known = {f.name for f in fields(Options)}
        unknown = set(options) - known
        if unknown:
            raise TypeError(f"不認得的選項：{'、'.join(sorted(unknown))}")
        self.opt = o = Options(**options)
        if o.depth_mode not in ("full", "fixed", "inf"):
            raise ValueError(f"不認得的 depth_mode：{o.depth_mode}")
        self.calib, self.size = calib, (int(size[0]), int(size[1]))
        W, H = self.size
        self.low = (max(8, W // o.low_scale), max(6, H // o.low_scale))
        self.K = calib.camera.K(self.size)
        self.K_low = calib.camera.K(self.low)
        self.xn_low, self.yn_low = geo.camera_rays(self.K_low, self.low)

        # 鏡頭有畸變就整張先拉直一次，之後都在拉直後的畫面上算
        self._undistort = None
        dist = np.asarray(calib.camera.dist, dtype=np.float64)
        if np.any(dist != 0):
            self._undistort = cv2.initUndistortRectifyMap(self.K, dist, None, self.K, self.size, cv2.CV_16SC2)

        self.up = JointUpsampler(self.size, self.low, o.jbu_radius, o.jbu_sigma_s)
        self.unmix = JointUpsampler(self.low, self.low, o.unmix_radius, o.unmix_radius / 2.0)
        self._lut_lum = range_lut(o.sigma_lum)
        self._lut_depth = range_lut(o.sigma_depth / (math.log(6000.0 / 30.0) / 255.0))   # 相對距離 → 深度碼的級數
        self._palette = iron_lut()
        # 低解析度每一格對應全解析度的哪個像素（取格子中央）
        self._pick = (np.minimum((np.arange(self.low[1]) * H // self.low[1]) + H // self.low[1] // 2, H - 1),
                      np.minimum((np.arange(self.low[0]) * W // self.low[0]) + W // self.low[0] // 2, W - 1))

        self._tof_filter = TofFilter(o.tof_sigma_mm, o.tof_sigma_rel, o.tof_speed_mm_s)
        self._thermal_filter = ThermalFilter(o.thermal_alpha)
        self._tof: deque = deque(maxlen=40)        # (取樣時間, Z (8, 8), 可信 (8, 8))
        self._thermal: deque = deque(maxlen=20)    # (取樣時間, 平滑後的熱像 (24, 32))
        # 相機整體位移的累積（當成原地轉動）：(相機取樣時間, yaw, pitch)，單位弧度
        self._track: deque = deque(maxlen=40)
        self._prev_small: np.ndarray | None = None
        self._hann = cv2.createHanningWindow(self.low, cv2.CV_32F)

    # ------------------------------------------------------------ 輸入
    def _sample_time(self, kind: str, t: float) -> float:
        return t - self.calib.latency_s.get(kind, 0.0) if self.opt.time_comp else t

    def push(self, ev: Event) -> None:
        """餵進 ToF、熱像事件（相機事件會被忽略，請用 render）。"""
        if ev.kind == "tof":
            ts = self._sample_time("tof", ev.t)
            z, ok = self._tof_filter.update(geo.tof_z(self.calib.tof, ev.data), ts)
            self._tof.append((ts, z, ok))
        elif ev.kind == "thermal":
            self._thermal.append((self._sample_time("thermal", ev.t), self._thermal_filter.update(ev.data)))

    @property
    def thermal_raw(self) -> np.ndarray | None:
        """最新一張沒有平滑過的熱像（只補過壞點）。警示要用這一張，才不會有延遲。"""
        return self._thermal_filter.raw

    @staticmethod
    def _latest(samples: deque, t: float):
        """取樣時間不晚於 t 的最新一筆；都比 t 晚就拿最早的那一筆。"""
        if not samples:
            return None
        for s in reversed(samples):
            if s[0] <= t + 1e-6:
                return s
        return samples[0]

    # ------------------------------------------------------------ 相機整體位移
    def _track_motion(self, small: np.ndarray, t_cam: float) -> None:
        yaw = pitch = 0.0
        if self._track and self._prev_small is not None and t_cam > self._track[-1][0]:
            (dx, dy), response = cv2.phaseCorrelate(self._prev_small, small, self._hann)
            yaw, pitch = self._track[-1][1], self._track[-1][2]
            if response > 0.05 and math.hypot(dx, dy) > 0.1:      # 靜止時的雜訊（約 0.05 格）不要累積
                # 畫面內容往右移 = 相機往左轉；yaw、pitch 的正方向見 geometry.rotation
                yaw -= math.atan(dx / self.K_low[0, 0])
                pitch -= math.atan(dy / self.K_low[1, 1])
        elif self._track:
            self._track.clear()                    # 時間倒退（重播別的資料集）：重新開始
        self._track.append((t_cam, yaw, pitch))
        self._prev_small = small

    def _turned(self, t_then: float) -> tuple[float, float]:
        """從 t_then 到最新一張相機幀，相機轉了多少（yaw、pitch，弧度）。"""
        ts = [s[0] for s in self._track]
        yaw = np.interp(t_then, ts, [s[1] for s in self._track])
        pitch = np.interp(t_then, ts, [s[2] for s in self._track])
        return self._track[-1][1] - float(yaw), self._track[-1][2] - float(pitch)

    # ------------------------------------------------------------ 每一幀
    def render(self, bgr: np.ndarray, t: float, mode: str = "overlay") -> Result:
        if mode not in MODES:
            raise ValueError(f"不認得的模式：{mode}")
        o, (W, H) = self.opt, self.size
        t0 = time.perf_counter()
        timing = {}

        def lap(name: str) -> None:
            nonlocal t0
            now = time.perf_counter()
            timing[name] = timing.get(name, 0.0) + (now - t0) * 1000
            t0 = now

        if bgr.shape[1] != W or bgr.shape[0] != H:
            bgr = cv2.resize(bgr, (W, H), interpolation=cv2.INTER_AREA)
        if self._undistort is not None:
            bgr = cv2.remap(bgr, self._undistort[0], self._undistort[1], cv2.INTER_LINEAR)
        gray = cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY)
        guide = cv2.GaussianBlur(gray, (0, 0), o.guide_blur) if o.guide_blur > 0 else gray
        lum_low = cv2.resize(guide, self.low, interpolation=cv2.INTER_AREA)

        # 1. 配對時間
        t_cam = self._sample_time("rgb", t)
        self._track_motion(lum_low.astype(np.float32), t_cam)
        tof = self._latest(self._tof, t_cam)
        th = self._latest(self._thermal, t_cam)
        age = {"tof": None if tof is None else t_cam - tof[0], "thermal": None if th is None else t_cam - th[0]}
        lap("prepare")

        # 4–6. 深度：64 點投影 → 三角網 → 補洞 → 邊緣引導放大
        extrap_low = np.ones((self.low[1], self.low[0]), bool)
        if o.depth_mode == "full" and tof is not None:
            motion = geo.rotation(*np.degrees(self._turned(tof[0]))).T if o.motion_comp else None   # 當時的相機座標 → 現在的
            inv_low, conf_low, extrap_low = depth_map.build(self.calib.tof, tof[1], self.K_low, self.low, lum_low, tof[2], motion,
                                                            o.edge_ratio, o.depth_fill, o.tau_fill, planar=o.planar)
            lap("depth_low")
            num, den = self.up.run([inv_low * conf_low, conf_low], [(guide, lum_low, self._lut_lum)])
            inv = np.divide(num, den, out=np.zeros((H, W), np.float32), where=den > 1e-6)
            lap("depth_up")
        else:
            value = 1.0 / o.fixed_z_mm if o.depth_mode == "fixed" else (1e-9 if o.depth_mode == "inf" else 0.0)
            inv = np.full((H, W), value, np.float32)
        with np.errstate(divide="ignore"):
            depth_mm = np.where(inv > 1e-8, 1.0 / inv, np.nan).astype(np.float32)
        extrapolated = cv2.resize(extrap_low.astype(np.uint8), (W, H), interpolation=cv2.INTER_NEAREST) > 0

        # 7–8. 熱像：低解析度對位和遮擋檢查 → 依深度和亮度放大
        temp = np.full((H, W), np.nan, np.float32)
        occluded = np.zeros((H, W), bool)
        ambient = None
        fade = 0.0
        if th is not None:
            frame = th[1]
            ambient = float(np.nanmedian(frame))
            turned = self._turned(th[0])
            motion = geo.rotation(*np.degrees(turned)) if o.motion_comp else None
            inv_pick = inv[np.ix_(*self._pick)]
            use_depth = o.depth_mode == "full"
            t_low, vis_low, in_low, mixed = register(self.calib.thermal, frame, inv_pick, self.xn_low, self.yn_low, motion,
                                                     o.far_mm, o.occlusion and use_depth, tol_rel=o.occl_tol)
            code_low = depth_code(inv_pick)
            guides_low = [(lum_low, lum_low, self._lut_lum)] + ([(code_low, code_low, self._lut_depth)] if use_depth else [])
            c = np.where(vis_low, np.where(mixed, o.mixed_weight, 1.0), 0.0).astype(np.float32)
            t_low = np.where(vis_low, t_low, 0.0).astype(np.float32)
            if o.unmix and mixed.any():
                # 混到兩個表面的熱像格：改用附近「同一個表面（深度、亮度相近）而且沒混到」的值
                s_t, s_c = self.unmix.run([t_low * c, c], guides_low)
                ok = s_c > 1e-6
                t_low = np.divide(s_t, s_c, out=t_low, where=ok)
                c = (ok & vis_low).astype(np.float32)
            lap("thermal_low")
            layers = [t_low * c, c, (in_low & ~vis_low).astype(np.float32), np.ones_like(c)]
            guides = [(guide, lum_low, self._lut_lum)] + ([(depth_code(inv), code_low, self._lut_depth)] if use_depth else [])
            s_t, s_c, s_occ, s_all = self.up.run(layers, guides)
            occluded = s_occ > 0.5 * s_all
            ok = (s_c > 1e-6) & ~occluded
            temp = np.divide(s_t, s_c, out=temp, where=ok)
            lap("thermal_up")
            # 熱像太舊就調淡；沒有做位移補償時，相機轉超過 2 格也調淡
            fade = float(np.clip(1 - (age["thermal"] - o.fade_start_s) / (o.fade_end_s - o.fade_start_s), 0, 1))
            if not o.motion_comp:
                cells = math.degrees(math.hypot(*turned)) / geo.CELL_DEG
                fade *= float(np.clip(1 - (cells - 2) / 4, 0.35, 1))

        # 9. 混色
        image = self._draw(mode, bgr, gray, temp, inv, extrapolated, ambient, fade, th[1] if th is not None else None)
        lap("blend")
        return Result(image, depth_mm, temp, occluded, age, extrapolated, ambient, timing)

    # ------------------------------------------------------------ 畫面
    def _colors(self, temp: np.ndarray, ambient: float, frame: np.ndarray) -> np.ndarray:
        """溫度 → 色盤。範圍跟著這一張熱像走，但至少涵蓋環境溫度 −5 到 +10 ℃，雜訊才不會被放大成顏色。"""
        lo = min(float(np.nanmin(frame)), ambient - 5.0)
        hi = max(float(np.nanmax(frame)), ambient + 10.0)
        idx = np.clip((np.nan_to_num(temp, nan=lo) - lo) * (255.0 / (hi - lo)), 0, 255).astype(np.uint8)
        return cv2.applyColorMap(idx, self._palette)

    def _draw(self, mode, bgr, gray, temp, inv, extrapolated, ambient, fade, frame) -> np.ndarray:
        o = self.opt
        if mode == "rgb" or (mode in ("overlay", "thermal") and ambient is None):
            return bgr.copy()
        if mode == "depth":
            out = cv2.applyColorMap(255 - depth_code(inv, 80.0, 4000.0), cv2.COLORMAP_TURBO)   # 對數距離：80 mm 紅 → 4 m 藍
            grey = cv2.cvtColor(gray, cv2.COLOR_GRAY2BGR)
            out[inv <= 1e-8] = (grey[inv <= 1e-8] * 0.5).astype(np.uint8)        # 沒有距離：暗的相機畫面
            dim = extrapolated & (inv > 1e-8)
            out[dim] = (out[dim] * 0.55 + grey[dim] * 0.45).astype(np.uint8)     # 借來的深度：調淡
            return out
        colors = self._colors(temp, ambient, frame)
        known = np.isfinite(temp)
        if mode == "overlay":
            with np.errstate(invalid="ignore"):
                a = np.clip((np.abs(temp - ambient) - o.alpha_lo_c) / (o.alpha_hi_c - o.alpha_lo_c), 0, 1) * (o.alpha_max * fade)
            a = np.where(known, a, 0).astype(np.float32)
            return cv2.blendLinear(bgr, colors, 1 - a, a)
        # thermal：整張熱像顏色，上面疊相機看到的邊緣；不知道溫度的地方留暗的相機畫面
        out = colors
        grey = cv2.cvtColor(gray, cv2.COLOR_GRAY2BGR)
        out[~known] = (grey[~known] * 0.4).astype(np.uint8)
        edges = cv2.Canny(gray, 40, 120) > 0
        out[edges] = (out[edges] * 0.3 + 255 * 0.7).astype(np.uint8)
        return out
