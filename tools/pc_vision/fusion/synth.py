"""合成場景：沒有硬體時用來驗證融合。從三個感測器各自的位置對同一個 3D 場景做光線投射。

用法（在 tools\\pc_vision 底下）：
  python -X utf8 -m fusion.synth                  全部情境寫到 D:\\TouchSense\\fusion\\data\\synth_<名稱>
  python -X utf8 -m fusion.synth cup_300 clutter  只寫指定的情境
  python -X utf8 -m fusion.synth --list           列出情境

場景：一面牆（或再加桌面）加上幾個盒子、圓盤，各有自己的花紋和溫度。世界座標 = 靜止時的相機座標。
情境：cup_150 / 300 / 600 / 1200（熱杯子在牆前面）、clutter（桌上的雜物）、pan8、pan4、tilt8（轉動）、slide8（平移）、
      miscal（熱像儀實際多轉 2°）。hard() 另外有幾種比較難的變化，給 evaluate 用。

三個感測器的模型（都是假設，還沒和實物比對過）
  相機    每個像素一條視線，之後加輕微模糊、雜訊（σ = 2 灰階）、JPEG 品質 85。
  ToF     每格切成 8 × 8 條視線。距離差不到 600 mm 的表面分不開，合成一群（VL53L5CX 資料手冊的多目標間隔）；
          回報「回波最強」那一群的距離，回波強度 ∝ Σ 1/Z²（假設反射率相同），距離取同樣權重的平均。
          所以近的物體只要佔一格的一小部分，那一格就讀到近的距離：物體在 ToF 眼中會比實際大一圈。
          再加 1.5% 的雜訊。4 m 內沒有東西就是無效（0）。
  熱像    每格切成 4 × 4 條視線取平均，再做 σ = 0.5 格的模糊（鏡頭和像元的串擾），加 σ = 0.3 ℃ 的雜訊。
          左右各 4 欄沒有資料（NaN），和手套一樣（見 calib.THERMAL_EMPTY）。
          移動的情境裡，一張熱像是曝光時間內 3 個時間點的平均。

時間：每一路有自己的取樣時間；Event.t = 取樣時間 + calib.latency_s[種類]（收到的時間）。
"""
from __future__ import annotations

import argparse
import copy
from dataclasses import dataclass, field
from pathlib import Path

import cv2
import numpy as np

from . import geometry as geo
from .calib import THERMAL_EMPTY, TOF_N, Calib, Camera
from .dataset import DATA_DIR, Event, Writer

SIZE = (640, 480)
AMBIENT_C = 25.0
TOF_RANGE_MM = 4000.0
TOF_SEPARATE_MM = 600.0          # 兩個目標至少差這麼遠才分得開
TOF_NOISE = 0.015
THERMAL_NOISE_C = 0.3
THERMAL_BLUR_CELLS = 0.5
# 取樣 → 電腦收到的延遲（秒）。假設值：相機含 JPEG 和 Wi-Fi；熱像含半個曝光時間和 UART。
LATENCY_S = {"rgb": 0.10, "tof": 0.04, "thermal": 0.15}
RATES_HZ = {"rgb": 10.0, "tof": 15.0, "thermal": 8.0}
NONE = 255                       # obj 圖裡「沒有打到任何東西」


# ---------------------------------------------------------------- 場景
@dataclass
class Shape:
    name: str
    kind: str                    # "plane"、"box"、"disc"
    p: tuple                     # plane：平面上一點；box：最小角；disc：圓心
    q: tuple                     # plane：法向量；box：最大角；disc：(半徑,)，圓面垂直 z 軸
    temp_c: float
    bgr: tuple[int, int, int]
    pattern: str = "plain"       # "plain"、"stripes"、"checker"、"noise"、"wall"
    period_mm: float = 25.0
    contrast: float = 0.15


@dataclass
class Pose:
    """相機在世界座標裡的姿態：P_W = O · P_C + c"""
    O: np.ndarray = field(default_factory=lambda: np.eye(3))
    c: np.ndarray = field(default_factory=lambda: np.zeros(3))


def _cast(shapes: list[Shape], origin: np.ndarray, dirs: np.ndarray):
    """origin (3,)、dirs (N, 3) → t (N,)（P = origin + t · dir，沒打到是 inf）、打到哪個 shape、打到的面朝哪一軸。"""
    n = len(dirs)
    best_t = np.full(n, np.inf)
    best_i = np.full(n, NONE, dtype=np.uint8)
    best_axis = np.zeros(n, dtype=np.uint8)
    with np.errstate(divide="ignore", invalid="ignore"):
        for i, s in enumerate(shapes):
            if s.kind == "plane":
                nrm = np.asarray(s.q, dtype=np.float64)
                t = ((np.asarray(s.p) - origin) @ nrm) / (dirs @ nrm)
                axis = np.full(n, int(np.argmax(np.abs(nrm))), dtype=np.uint8)
            elif s.kind == "disc":
                t = (s.p[2] - origin[2]) / dirs[:, 2]
                hit = origin[None, :2] + t[:, None] * dirs[:, :2] - np.asarray(s.p[:2])
                t = np.where(hit[:, 0] ** 2 + hit[:, 1] ** 2 <= s.q[0] ** 2, t, np.inf)
                axis = np.full(n, 2, dtype=np.uint8)
            elif s.kind == "box":
                t1 = (np.asarray(s.p) - origin) / dirs
                t2 = (np.asarray(s.q) - origin) / dirs
                lo, hi = np.minimum(t1, t2), np.maximum(t1, t2)
                t_in, t_out = lo.max(axis=1), hi.min(axis=1)
                t = np.where(t_out >= t_in, t_in, np.inf)
                axis = lo.argmax(axis=1).astype(np.uint8)
            else:
                raise ValueError(f"不認得的形狀：{s.kind}")
            t = np.where(np.isfinite(t) & (t > 1e-6), t, np.inf)
            closer = t < best_t
            best_t = np.where(closer, t, best_t)
            best_i[closer] = i
            best_axis = np.where(closer, axis, best_axis)
    return best_t, best_i, best_axis


def _hash(i: np.ndarray, j: np.ndarray) -> np.ndarray:
    v = np.sin(i * 12.9898 + j * 78.233) * 43758.5453
    return v - np.floor(v)


def _value_noise(a: np.ndarray, b: np.ndarray, period: float) -> np.ndarray:
    """−1 到 1 的平滑雜訊，格子大小 period。"""
    x, y = a / period, b / period
    i, j = np.floor(x), np.floor(y)
    fx, fy = x - i, y - j
    fx, fy = fx * fx * (3 - 2 * fx), fy * fy * (3 - 2 * fy)
    v = (_hash(i, j) * (1 - fx) + _hash(i + 1, j) * fx) * (1 - fy) + (_hash(i, j + 1) * (1 - fx) + _hash(i + 1, j + 1) * fx) * fy
    return v * 2 - 1


def _colors(shapes: list[Shape], origin: np.ndarray, dirs: np.ndarray, t: np.ndarray, idx: np.ndarray, axis: np.ndarray) -> np.ndarray:
    """打到的點的顏色 (N, 3) float，BGR。沒打到的是深灰。"""
    out = np.full((len(dirs), 3), 40.0)
    shade = np.array([0.72, 0.86, 1.0])            # 朝 x、y、z 軸的面各自的亮度
    for i, s in enumerate(shapes):
        m = idx == i
        if not m.any():
            continue
        p = origin + t[m, None] * dirs[m]
        ax = axis[m]
        a = np.where(ax == 0, p[:, 2], p[:, 0])     # 面上的兩個座標
        b = np.where(ax == 1, p[:, 2], p[:, 1])
        if s.pattern == "stripes":
            v = np.where(np.floor(a / s.period_mm) % 2 == 0, 1.0, -1.0)
        elif s.pattern == "checker":
            v = np.where((np.floor(a / s.period_mm) + np.floor(b / s.period_mm)) % 2 == 0, 1.0, -1.0)
        elif s.pattern == "noise":
            v = _value_noise(a, b, s.period_mm)
        elif s.pattern == "wall":                   # 兩種尺度的雜訊加上磁磚縫
            v = 0.6 * _value_noise(a, b, s.period_mm) + 0.4 * _value_noise(a + 37.0, b - 11.0, s.period_mm / 4)
            gap = (np.abs((a / 300.0) % 1.0 - 0.5) > 0.49) | (np.abs((b / 300.0) % 1.0 - 0.5) > 0.49)
            v = np.where(gap, -2.0, v)
        else:
            v = np.zeros(len(p))
        out[m] = np.asarray(s.bgr, dtype=np.float64)[None, :] * (shade[ax] * (1 + s.contrast * v))[:, None]
    return out


# ---------------------------------------------------------------- 三個感測器
def _camera_dirs(cam: Camera, size: tuple[int, int]) -> np.ndarray:
    """相機每個像素的視線 (N, 3)，z = 1。有畸變係數時先把像素換成沒有畸變的方向。"""
    w, h = size
    K = cam.K(size)
    u, v = np.meshgrid(np.arange(w, dtype=np.float64), np.arange(h, dtype=np.float64))
    if any(abs(k) > 0 for k in cam.dist):
        pts = np.stack([u.ravel(), v.ravel()], axis=-1).reshape(-1, 1, 2)
        xy = cv2.undistortPoints(pts, K, np.asarray(cam.dist, dtype=np.float64)).reshape(-1, 2)
    else:
        xy = np.stack([(u.ravel() - K[0, 2]) / K[0, 0], (v.ravel() - K[1, 2]) / K[1, 1]], axis=-1)
    return np.concatenate([xy, np.ones((len(xy), 1))], axis=1)


def _world_rays(pose: Pose, sensor, dirs_s: np.ndarray):
    """感測器座標裡的視線 → 世界座標的起點和方向。sensor = None 代表相機。"""
    if sensor is None:
        return pose.c, dirs_s @ pose.O.T
    return pose.c + pose.O @ np.asarray(sensor.t_mm), dirs_s @ (pose.O @ np.asarray(sensor.R)).T


def render_camera(shapes: list[Shape], calib: Calib, pose: Pose, size: tuple[int, int] = SIZE):
    """回傳 (BGR float 影像、每個像素的真實 Z、真實溫度、物體編號)。還沒加雜訊。"""
    w, h = size
    origin, dirs = _world_rays(pose, None, _camera_dirs(calib.camera, size))
    t, idx, axis = _cast(shapes, origin, dirs)
    img = _colors(shapes, origin, dirs, t, idx, axis).reshape(h, w, 3)
    temps = np.array([s.temp_c for s in shapes] + [AMBIENT_C])
    temp = temps[np.minimum(idx, len(shapes))].reshape(h, w).astype(np.float32)
    z = np.where(np.isfinite(t), t, np.nan).reshape(h, w).astype(np.float32)     # 視線的 z = 1，所以 t 就是 Z
    return img, z, temp, idx.reshape(h, w)


def tof_reading(z: np.ndarray) -> float:
    """一格裡多條視線的距離 → 這一格的讀值（還沒加雜訊）。0 = 無效。模型見檔頭。"""
    z = np.sort(z[np.isfinite(z) & (z <= TOF_RANGE_MM) & (z > 0)])
    if z.size == 0:
        return 0.0
    cuts = np.nonzero(np.diff(z) >= TOF_SEPARATE_MM)[0] + 1
    best, reading = 0.0, 0.0
    for group in np.split(z, cuts):
        w = 1.0 / group ** 2
        if w.sum() > best:
            best, reading = w.sum(), float((group * w).sum() / w.sum())
    return reading


def render_tof(shapes: list[Shape], calib: Calib, pose: Pose, rng: np.random.Generator, sub: int = 8) -> np.ndarray:
    rays = geo.tof_rays(calib.tof, sub).reshape(-1, 3)
    origin, dirs = _world_rays(pose, calib.tof, rays)
    t, _, _ = _cast(shapes, origin, dirs)
    if calib.tof.radial:                                   # 讀值是斜距
        t = t * np.linalg.norm(rays, axis=1)
    t = t.reshape(TOF_N, sub, TOF_N, sub).transpose(0, 2, 1, 3).reshape(TOF_N, TOF_N, -1)
    out = np.zeros((TOF_N, TOF_N))
    for r in range(TOF_N):
        for c in range(TOF_N):
            out[r, c] = tof_reading(t[r, c])
    out = out * (1 + TOF_NOISE * rng.standard_normal(out.shape))
    return np.clip(np.round(out), 0, 65535).astype(np.uint16)


def render_thermal_clean(shapes: list[Shape], calib: Calib, pose: Pose, sub: int = 4) -> np.ndarray:
    """沒有雜訊的 24 × 32 熱像。"""
    u, v = geo.thermal_grid(sub)
    rays = geo.thermal_rays(calib.thermal, u, v).reshape(-1, 3)
    origin, dirs = _world_rays(pose, calib.thermal, rays)
    _, idx, _ = _cast(shapes, origin, dirs)
    temps = np.array([s.temp_c for s in shapes] + [AMBIENT_C])
    fine = temps[np.minimum(idx, len(shapes))].reshape(u.shape[0] // sub, sub, u.shape[1] // sub, sub)
    cells = fine.mean(axis=(1, 3)).astype(np.float32)
    cells = cv2.GaussianBlur(cells, (0, 0), THERMAL_BLUR_CELLS, borderType=cv2.BORDER_REPLICATE)
    cells[:, :THERMAL_EMPTY] = cells[:, -THERMAL_EMPTY:] = np.nan
    return cells


# ---------------------------------------------------------------- 情境
@dataclass
class Scenario:
    name: str
    events: list[Event]               # 依收到的時間排序；rgb 已經過一次 JPEG
    calib: Calib                      # 交給 Fusion 的校正
    calib_true: Calib                 # 產生資料用的校正（通常和 calib 相同）
    truth_z: np.ndarray               # (N, 高, 寬) float32 mm，NaN = 沒打到；靜止情境 N = 1
    truth_temp: np.ndarray            # (N, 高, 寬) float32 ℃
    truth_obj: np.ndarray             # (N, 高, 寬) uint8 物體編號，255 = 沒打到
    objects: list[str]                # 編號 → 名稱
    temps: list[float]                # 編號 → 溫度
    hot: int                          # 要評估的那個熱物體的編號
    moving: bool = False
    notes: str = ""

    def truth_index(self, rgb_index: int) -> int:
        """第幾張相機幀 → 標準答案的索引。"""
        return rgb_index if self.moving else 0


def _jpeg(img: np.ndarray, rng: np.random.Generator) -> bytes:
    img = cv2.GaussianBlur(img, (0, 0), 0.6) + rng.normal(0.0, 2.0, img.shape)
    ok, buf = cv2.imencode(".jpg", np.clip(img, 0, 255).astype(np.uint8), [cv2.IMWRITE_JPEG_QUALITY, 85])
    assert ok
    return buf.tobytes()


def build(name: str, shapes: list[Shape], hot: str, calib: Calib | None = None, calib_true: Calib | None = None,
          pose_at=None, duration_s: float = 1.0, thermal_hz: float = 8.0, seed: int = 0, notes: str = "",
          size: tuple[int, int] = SIZE) -> Scenario:
    """把場景變成三路事件。pose_at(t) → Pose；None 代表相機不動。"""
    rng = np.random.default_rng(seed)
    calib = copy.deepcopy(calib or Calib.nominal())
    calib.latency_s = dict(LATENCY_S)
    calib_true = copy.deepcopy(calib_true or calib)
    calib_true.latency_s = dict(LATENCY_S)
    moving = pose_at is not None
    pose_at = pose_at or (lambda t: Pose())
    rates = dict(RATES_HZ, thermal=thermal_hz)
    phase = {"rgb": 0.020, "tof": 0.011, "thermal": 0.037}       # 三路的取樣時間互相錯開
    exposure = 0.5 / thermal_hz                                   # 熱像曝光時間（假設是半個週期）

    samples = sorted((phase[k] + i / rates[k], k) for k in rates for i in range(int((duration_s - phase[k]) * rates[k]) + 1))
    events: list[tuple[float, str, object]] = []
    tz, tt, to = [], [], []
    static: dict[str, object] = {}
    for t, kind in samples:
        pose = pose_at(t)
        if kind == "rgb":
            if moving or "rgb" not in static:
                static["rgb"] = render_camera(shapes, calib_true, pose, size)
                img, z, temp, obj = static["rgb"]
                tz.append(z), tt.append(temp), to.append(obj)
            data = np.frombuffer(_jpeg(static["rgb"][0], rng), dtype=np.uint8)
        elif kind == "tof":
            data = render_tof(shapes, calib_true, pose, rng)
        else:
            if moving:
                clean = np.mean([render_thermal_clean(shapes, calib_true, pose_at(t + d * exposure)) for d in (-0.33, 0.0, 0.33)], axis=0)
            else:
                if "thermal" not in static:
                    static["thermal"] = render_thermal_clean(shapes, calib_true, pose)
                clean = static["thermal"]
            data = (clean + rng.normal(0.0, THERMAL_NOISE_C, clean.shape)).astype(np.float32)
        events.append((t + LATENCY_S[kind], kind, data))
    events.sort(key=lambda e: e[0])
    out = []
    n_rgb = 0
    for t, kind, data in events:
        if kind == "rgb":
            n_rgb += 1
            out.append(Event("rgb", t, cv2.imdecode(data, cv2.IMREAD_COLOR), {"frame_id": n_rgb, "capture_ms": None, "jpeg": data}))
        else:
            out.append(Event(kind, t, data))
    names = [s.name for s in shapes]
    return Scenario(name, out, calib, calib_true, np.stack(tz), np.stack(tt), np.stack(to), names,
                    [s.temp_c for s in shapes], names.index(hot), moving, notes)


CUP_BGR = (60, 70, 170)
WALL_BGR = (176, 182, 186)


def _wall(z: float = 1500.0) -> Shape:
    return Shape("wall", "plane", (0, 0, z), (0, 0, -1), AMBIENT_C, WALL_BGR, "wall", 120.0, 0.10)


def _cup(z: float, x: float | None = None, y: float | None = None, temp: float = 60.0, bgr: tuple = CUP_BGR,
         pattern: str = "stripes", contrast: float = 0.12) -> Shape:
    """杯子大小的熱物體：寬 80、高 95、深 80 mm，正面在 z。預設稍微偏離畫面中央。"""
    x = 0.035 * z if x is None else x
    y = -0.02 * z if y is None else y
    return Shape("cup", "box", (x - 40, y - 47.5, z), (x + 40, y + 47.5, z + 80), temp, bgr, pattern, 16.0, contrast)


def cup(z_mm: float, calib: Calib | None = None, calib_true: Calib | None = None, seed: int = 0, name: str | None = None,
        wall_mm: float = 1500.0, xy: tuple[float, float] | None = None, bgr: tuple = CUP_BGR, pattern: str = "stripes",
        contrast: float = 0.12) -> Scenario:
    """(a) 60 ℃ 的杯子放在 25 ℃ 的牆前面。其餘參數用來做比較難的變化：牆的距離、杯子的位置、顏色和花紋。"""
    x, y = xy if xy is not None else (None, None)
    return build(name or f"cup_{z_mm:.0f}", [_wall(wall_mm), _cup(z_mm, x, y, bgr=bgr, pattern=pattern, contrast=contrast)], "cup",
                 calib, calib_true, seed=seed, notes=f"60 ℃、寬 80 mm 的盒子，正面在 {z_mm:.0f} mm；牆在 {wall_mm:.0f} mm、25 ℃")


HARD_CASES = {
    "和牆同色": dict(bgr=WALL_BGR, pattern="plain"),
    "比牆暗一點": dict(bgr=(150, 160, 165), pattern="plain"),
    "強烈的格子花紋": dict(pattern="checker", contrast=0.4),
    "牆只遠 150 mm": dict(wall_mm=None),                 # wall_mm 在 hard() 裡依杯子的距離決定
    "偏到畫面角落": dict(xy=None),                        # xy 在 hard() 裡依杯子的距離決定
}


def hard(case: str, z_mm: float) -> Scenario:
    """比較難的變化（evaluate 的 (e)）。"""
    kw = dict(HARD_CASES[case])
    if "wall_mm" in kw:
        kw["wall_mm"] = z_mm + 150.0
    if "xy" in kw:
        kw["xy"] = (0.37 * z_mm, 0.2 * z_mm)             # 右下方約 20°、11°：一部分在 ToF 視野外
    return cup(z_mm, name=f"{case}_{z_mm:.0f}", **kw)


def clutter(seed: int = 0) -> Scenario:
    """(b) 桌上的雜物：近處的冰罐子擋住熱杯子的一部分，遠處還有一個和牆顏色相近的溫熱圓盤。"""
    shapes = [
        _wall(),
        Shape("table", "plane", (0, 140, 0), (0, -1, 0), 24.0, (120, 150, 175), "noise", 60.0, 0.10),
        Shape("hot", "box", (-20, 30, 450), (70, 140, 540), 60.0, (60, 70, 170), "stripes", 16.0, 0.12),
        Shape("cold", "box", (-85, 40, 230), (-5, 140, 290), 8.0, (190, 120, 50), "checker", 20.0, 0.10),
        Shape("warm", "disc", (230, -60, 800), (45,), 40.0, (150, 165, 180), "plain"),
    ]
    return build("clutter", shapes, "hot", seed=seed,
                 notes="冰罐子（8 ℃、230 mm）在熱杯子（60 ℃、450 mm）左前方：相機看得到的熱杯子左半邊，熱像儀看過去被冰罐子擋住")


def _moving_shapes() -> list[Shape]:
    return [_wall(), _cup(300.0, 0.0, 0.0),
            Shape("box", "box", (-420, -60, 520), (-300, 80, 620), AMBIENT_C, (70, 130, 90), "checker", 30.0, 0.15)]


def pan(thermal_hz: float = 8.0, deg_per_s: float = 57.0, seed: int = 0) -> Scenario:
    """(c) 相機以每秒 57° 左右掃過 300 mm 處的熱杯子（相當於手每秒移動 30 cm）。"""
    T = 1.0
    return build(f"pan{thermal_hz:.0f}", _moving_shapes(), "cup", pose_at=lambda t: Pose(O=geo.rotation(yaw_deg=deg_per_s * (t - T / 2))),
                 duration_s=T, thermal_hz=thermal_hz, seed=seed,
                 notes=f"原地左右轉動 {deg_per_s:.0f}°/秒；相機 10 幀/秒、ToF 15 Hz、熱像 {thermal_hz:.0f} Hz")


def tilt(thermal_hz: float = 8.0, deg_per_s: float = 40.0, seed: int = 0) -> Scenario:
    """(c) 相機以每秒 40° 由上往下掃過熱杯子。"""
    T = 1.0
    return build(f"tilt{thermal_hz:.0f}", _moving_shapes(), "cup", pose_at=lambda t: Pose(O=geo.rotation(pitch_deg=deg_per_s * (t - T / 2))),
                 duration_s=T, thermal_hz=thermal_hz, seed=seed,
                 notes=f"原地上下轉動 {deg_per_s:.0f}°/秒；相機 10 幀/秒、ToF 15 Hz、熱像 {thermal_hz:.0f} Hz")


def slide(thermal_hz: float = 8.0, mm_per_s: float = 300.0, seed: int = 0) -> Scenario:
    """(c') 相機不轉，往右平移每秒 30 cm：近的東西在畫面上動得比遠的快。"""
    T = 1.0
    return build(f"slide{thermal_hz:.0f}", _moving_shapes(), "cup", pose_at=lambda t: Pose(c=np.array([mm_per_s * (t - T / 2), 0.0, 0.0])),
                 duration_s=T, thermal_hz=thermal_hz, seed=seed,
                 notes=f"往右平移 {mm_per_s:.0f} mm/秒；相機 10 幀/秒、ToF 15 Hz、熱像 {thermal_hz:.0f} Hz")


def miscal(seed: int = 0) -> Scenario:
    """(d) 熱像儀實際上比校正檔多轉了 2°（yaw），其餘和 cup_300 相同。"""
    true = Calib.nominal()
    true.thermal.R = geo.rotation(yaw_deg=2.0).tolist()
    return cup(300.0, calib=Calib.nominal(), calib_true=true, seed=seed, name="miscal")


SCENARIOS = {
    "cup_150": lambda: cup(150.0), "cup_300": lambda: cup(300.0), "cup_600": lambda: cup(600.0), "cup_1200": lambda: cup(1200.0),
    "clutter": clutter, "pan8": lambda: pan(8.0), "pan4": lambda: pan(4.0), "tilt8": lambda: tilt(8.0), "slide8": lambda: slide(8.0),
    "miscal": miscal,
}


def make(name: str) -> Scenario:
    if name not in SCENARIOS:
        raise ValueError(f"沒有這個情境：{name}。可用的有 {'、'.join(SCENARIOS)}")
    return SCENARIOS[name]()


def write(scn: Scenario, path: str | Path) -> Path:
    """寫成資料集。meta.json 的 calib 是交給 Fusion 的那一份；標準答案在 truth\\。"""
    path = Path(path)
    with Writer(path, source="synth", notes=f"{scn.name}：{scn.notes}", calib=scn.calib.to_dict()) as w:
        for ev in scn.events:
            if ev.kind == "rgb":
                w.add_rgb(ev.t, ev.meta["jpeg"].tobytes(), frame_id=ev.meta["frame_id"])
            elif ev.kind == "tof":
                w.add_tof(ev.t, ev.data)
            else:
                w.add_thermal(ev.t, ev.data)
        z = np.where(np.isnan(scn.truth_z), 0, np.clip(np.round(scn.truth_z), 0, 65535)).astype(np.uint16)
        w.add_truth("z_mm", z, "每張相機幀每個像素的真實 Z（mm，0 = 沒打到）。靜止情境只有一張")
        w.add_truth("temp_c", scn.truth_temp.astype(np.float16), "每個像素的真實溫度（℃）")
        w.add_truth("obj", scn.truth_obj, "每個像素的物體編號（255 = 沒打到），輪廓由此而來")
        w.meta["objects"] = [{"id": i, "name": n, "temp_c": t} for i, (n, t) in enumerate(zip(scn.objects, scn.temps))]
        w.meta["hot"] = scn.hot
        w.meta["moving"] = scn.moving
        w.meta["calib_true"] = scn.calib_true.to_dict()
    return path


def main() -> None:
    ap = argparse.ArgumentParser(description="產生合成資料集")
    ap.add_argument("names", nargs="*", help="情境名稱；不給就是全部")
    ap.add_argument("--out", default=str(DATA_DIR / "data"), help="輸出的上層資料夾")
    ap.add_argument("--list", action="store_true", help="只列出情境名稱")
    args = ap.parse_args()
    if args.list:
        print("\n".join(SCENARIOS))
        return
    for name in args.names or list(SCENARIOS):
        scn = make(name)
        path = write(scn, Path(args.out) / f"synth_{name}")
        counts = {k: sum(e.kind == k for e in scn.events) for k in ("rgb", "tof", "thermal")}
        print(f"{name}：相機 {counts['rgb']}、ToF {counts['tof']}、熱像 {counts['thermal']} 筆 → {path}")


if __name__ == "__main__":
    main()
