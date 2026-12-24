"""幾何：三個感測器的視線、投影和座標轉換。座標定義和投影模型見 calib.py。

這裡的函式都不保存狀態。點的陣列形狀是 (..., 3)，單位 mm。
"""
from __future__ import annotations

import math

import numpy as np

from .calib import THERMAL_H, THERMAL_W, TOF_N, Thermal, Tof

CELL_DEG = 110.0 / THERMAL_W          # 熱像一格的角度（評估時用的單位）


# ---------------------------------------------------------------- 旋轉
def rotation(yaw_deg: float = 0.0, pitch_deg: float = 0.0, roll_deg: float = 0.0) -> np.ndarray:
    """R = Ry(yaw) · Rx(pitch) · Rz(roll)。相機座標 x 向右、y 向下、z 向前：
    yaw 為正時 z 軸轉向 +x（往右看），pitch 為正時 z 軸轉向 +y（往下看）。"""
    y, p, r = (math.radians(v) for v in (yaw_deg, pitch_deg, roll_deg))
    ry = np.array([[math.cos(y), 0, math.sin(y)], [0, 1, 0], [-math.sin(y), 0, math.cos(y)]])
    rx = np.array([[1, 0, 0], [0, math.cos(p), math.sin(p)], [0, -math.sin(p), math.cos(p)]])
    rz = np.array([[math.cos(r), -math.sin(r), 0], [math.sin(r), math.cos(r), 0], [0, 0, 1]])
    return ry @ rx @ rz


def to_camera(sensor: Tof | Thermal, p_s: np.ndarray) -> np.ndarray:
    """P_C = R · P_S + t"""
    return p_s @ np.asarray(sensor.R, dtype=np.float64).T + np.asarray(sensor.t_mm, dtype=np.float64)


def from_camera(sensor: Tof | Thermal, p_c: np.ndarray) -> np.ndarray:
    """P_S = Rᵀ · (P_C − t)"""
    return (p_c - np.asarray(sensor.t_mm, dtype=np.float64)) @ np.asarray(sensor.R, dtype=np.float64)


# ---------------------------------------------------------------- 相機（pinhole，已去畸變）
def camera_rays(K: np.ndarray, size: tuple[int, int]) -> tuple[np.ndarray, np.ndarray]:
    """每個像素的視線 (x, y, 1)：回傳 x、y 兩張 (高, 寬) float32。"""
    w, h = size
    x = (np.arange(w, dtype=np.float32) - K[0, 2]) / K[0, 0]
    y = (np.arange(h, dtype=np.float32) - K[1, 2]) / K[1, 1]
    return np.broadcast_to(x[None, :], (h, w)).copy(), np.broadcast_to(y[:, None], (h, w)).copy()


def camera_project(K: np.ndarray, p_c: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    z = p_c[..., 2]
    return K[0, 0] * p_c[..., 0] / z + K[0, 2], K[1, 1] * p_c[..., 1] / z + K[1, 2]


# ---------------------------------------------------------------- ToF（pinhole，8 × 8）
def tof_rays(tof: Tof, sub: int = 1) -> np.ndarray:
    """每格的視線 (x, y, 1)，形狀 (8·sub, 8·sub, 3)。sub > 1 時把每格再切成 sub × sub 條（合成資料用）。"""
    n = TOF_N * sub
    idx = (np.arange(n) + 0.5) / sub - 0.5              # 畫面座標：第 c 格中心在 x = c
    x = (idx - tof.cx) / tof.fx
    y = (idx - tof.cy) / tof.fy
    rays = np.ones((n, n, 3))
    rays[..., 0] = x[None, :]
    rays[..., 1] = y[:, None]
    return rays


def tof_z(tof: Tof, dist_mm: np.ndarray) -> np.ndarray:
    """讀值換成垂直距離 Z。radial = True 時讀值是斜距，要乘上視線和光軸夾角的 cos。"""
    d = np.asarray(dist_mm, dtype=np.float32)
    if not tof.radial:
        return d
    rays = tof_rays(tof)
    return (d / np.linalg.norm(rays, axis=-1)).astype(np.float32)


def tof_points_camera(tof: Tof, z_mm: np.ndarray) -> np.ndarray:
    """64 個格中心乘上 Z，轉到相機座標。形狀 (8, 8, 3)；Z 是 NaN 的格結果也是 NaN。"""
    p_t = tof_rays(tof) * np.asarray(z_mm, dtype=np.float64)[..., None]
    return to_camera(tof, p_t)


# ---------------------------------------------------------------- 熱像（equidistant 或 pinhole）
def thermal_project(th: Thermal, p_m: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """熱像座標裡的點 → 熱像畫面座標 (u, v)。在感測器後方的點回傳 NaN。"""
    x, y, z = p_m[..., 0], p_m[..., 1], p_m[..., 2]
    with np.errstate(divide="ignore", invalid="ignore"):
        if th.model == "pinhole":
            k = np.where(z > 0, 1.0 / z, np.nan)
        else:
            r = np.hypot(x, y)
            theta = np.arctan2(r, z)
            k = np.where(r > 1e-9 * np.abs(z), theta / r, 1.0 / z)     # r → 0 時 θ/r → 1/z
            k = np.where((z > 0) | (r > 0), k, np.nan)
    return th.cx + th.fx * k * x, th.cy + th.fy * k * y


def thermal_rays(th: Thermal, u: np.ndarray, v: np.ndarray) -> np.ndarray:
    """熱像畫面座標 → 視線 (x, y, 1)。只適用於和光軸夾角小於 90° 的方向。"""
    a = (np.asarray(u, dtype=np.float64) - th.cx) / th.fx
    b = (np.asarray(v, dtype=np.float64) - th.cy) / th.fy
    if th.model == "equidistant":
        theta = np.hypot(a, b)
        with np.errstate(divide="ignore", invalid="ignore"):
            k = np.where(theta > 1e-9, np.tan(theta) / theta, 1.0)
        a, b = a * k, b * k
    return np.stack([a, b, np.ones_like(a)], axis=-1)


def thermal_grid(sub: int = 1) -> tuple[np.ndarray, np.ndarray]:
    """熱像每格（或每格再切 sub × sub）的畫面座標。"""
    u = (np.arange(THERMAL_W * sub) + 0.5) / sub - 0.5
    v = (np.arange(THERMAL_H * sub) + 0.5) / sub - 0.5
    return np.meshgrid(u, v)


# ---------------------------------------------------------------- 單位換算
def pixels_to_cells(err_px: float, fx_cam: float) -> float:
    """相機畫面中央的像素誤差換成熱像格（1 格 = 110° ÷ 32）。"""
    return math.degrees(math.atan(err_px / fx_cam)) / CELL_DEG
