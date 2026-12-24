"""熱像：依深度對位到相機畫面、遮擋檢查、色盤。"""
from __future__ import annotations

import cv2
import numpy as np

from .calib import THERMAL_H, THERMAL_W, Thermal
from .geometry import thermal_project

# 和 App 的 HeatVision.kt（ironLut）相同的色盤節點，RGB
IRON_STOPS = [(0, 0, 0), (32, 0, 96), (128, 0, 128), (220, 40, 40), (255, 150, 0), (255, 230, 60), (255, 255, 255)]


def iron_lut() -> np.ndarray:
    """256 色的鐵紅色盤，(256, 1, 3) uint8、BGR。算法和 App 一樣（線性內插後去掉小數）。"""
    stops = np.asarray(IRON_STOPS, dtype=np.float32)
    t = np.arange(256, dtype=np.float32) / 255.0 * (len(stops) - 1)
    k = np.minimum(np.floor(t).astype(int), len(stops) - 2)
    f = (t - k)[:, None]
    rgb = (stops[k] + (stops[k + 1] - stops[k]) * f).astype(np.int32)
    return rgb[:, None, ::-1].astype(np.uint8)


def register(th: Thermal, frame: np.ndarray, inv_z: np.ndarray, xn: np.ndarray, yn: np.ndarray,
             motion: np.ndarray | None = None, far_mm: float = 4000.0, occlusion: bool = True,
             zbuf_scale: int = 2, tol_rel: float = 0.15, tol_mm: float = 20.0,
             mix_ratio: float = 1.3) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """相機（低解析度）每個像素 → 熱像上的位置 → 取溫度，並檢查熱像儀看不看得到這一點。

    inv_z：每個像素的 1/Z（0 = 不知道，當成 far_mm）。xn、yn：像素視線 (x, y, 1)。
    motion：3×3 旋轉，把「現在」相機座標裡的點轉到「熱像取樣當時」的相機座標（時間補償）；None = 不補償。
    步驟：P_C = Z · (xn, yn, 1) → P_M = Rᵀ · (P_C − t) → 熱像投影 → 雙線性取樣。
    遮擋：把所有點依熱像儀的視角畫進一張小的距離圖（每格留最近的），某一點比那張圖遠超過容許值，
          就是被前面的東西擋住。容許值隨深度圖的坡度放寬，斜面才不會被自己擋住。
    混到：那張距離圖上，某一格前後一格的範圍內同時有近有遠（最遠 ÷ 最近 > mix_ratio），或旁邊是被擋住、相機看不到的區域，
          代表這個熱像格的讀數可能混了兩個表面的溫度，之後放大時要盡量改用旁邊沒混到的值。
    回傳 (溫度，NaN = 熱像視野外；看得到；在熱像視野內；混到)。occlusion = False 時後兩項檢查都不做。
    """
    z = np.where(inv_z > 0, 1.0 / np.maximum(inv_z, 1e-9), far_mm).astype(np.float64)
    p = np.stack([xn * z, yn * z, z], axis=-1)
    if motion is not None:
        p = p @ motion.T
    p_m = (p - np.asarray(th.t_mm, dtype=np.float64)) @ np.asarray(th.R, dtype=np.float64)
    u, v = thermal_project(th, p_m)
    with np.errstate(invalid="ignore"):
        inside = (u >= -0.5) & (u <= THERMAL_W - 0.5) & (v >= -0.5) & (v <= THERMAL_H - 0.5)
    u32 = np.where(inside, u, 0).astype(np.float32)
    v32 = np.where(inside, v, 0).astype(np.float32)
    temp = cv2.remap(frame, u32, v32, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
    temp[~inside] = np.nan

    visible = inside.copy()
    mixed = np.zeros(inside.shape, bool)
    if occlusion:
        rho = np.linalg.norm(p_m, axis=-1).astype(np.float32)
        s = zbuf_scale
        iu = np.clip(((u32 + 0.5) * s).astype(int), 0, THERMAL_W * s - 1)
        iv = np.clip(((v32 + 0.5) * s).astype(int), 0, THERMAL_H * s - 1)
        zbuf = np.full((THERMAL_H * s, THERMAL_W * s), np.inf, np.float32)
        np.minimum.at(zbuf, (iv[inside], iu[inside]), rho[inside])
        # 深度圖的坡度（相鄰像素 1/Z 的相對變化）：一格距離圖大約蓋住 2–3 個像素
        iz = np.where(inv_z > 0, inv_z, 1.0 / far_mm)
        gx = np.abs(np.diff(iz, axis=1, prepend=iz[:, :1]))
        gy = np.abs(np.diff(iz, axis=0, prepend=iz[:1, :]))
        slope = np.minimum(0.5, 2.5 * np.maximum(gx, gy) / iz)
        visible &= rho <= zbuf[iv, iu] * (1 + tol_rel + slope) + tol_mm
        k = np.ones((2 * s + 1, 2 * s + 1), np.uint8)                     # 前後各一個熱像格
        nearest = cv2.erode(zbuf, k)                                      # 沒有點的格是 inf，取最小時不影響
        # 相機視野裡卻沒有任何點落進去的格（被近物擋住的背景）當成「很遠」；零星的空格不算
        hole = np.zeros(zbuf.shape, np.uint8)
        if inside.any():
            r0, r1, c0, c1 = iv[inside].min(), iv[inside].max(), iu[inside].min(), iu[inside].max()
            hole[r0:r1 + 1, c0:c1 + 1] = ~np.isfinite(zbuf[r0:r1 + 1, c0:c1 + 1])
        hole = cv2.morphologyEx(hole, cv2.MORPH_OPEN, np.ones((2, 2), np.uint8)) > 0
        farthest = cv2.dilate(np.where(hole, 1e9, np.where(np.isfinite(zbuf), zbuf, 0)).astype(np.float32), k)
        mixed = (farthest / mix_ratio > nearest)[iv, iu] & inside
    return temp, visible, inside, mixed


def depth_code(inv_z: np.ndarray, z_min: float = 30.0, z_max: float = 6000.0) -> np.ndarray:
    """1/Z → 0–255 的對數深度碼（每一級約 2% 的距離），給邊緣引導放大當引導圖。0 或不知道 → 255。"""
    k = 255.0 / np.log(z_max / z_min)
    code = cv2.log(np.maximum(inv_z, 1e-9).astype(np.float32) * z_min)
    return np.clip(code * -k, 0, 255).astype(np.uint8)
