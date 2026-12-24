"""濾波：ToF 每格一個卡爾曼、熱像補洞和平滑、邊緣引導放大（joint bilateral upsampling）。"""
from __future__ import annotations

import warnings

import cv2
import numpy as np


# ---------------------------------------------------------------- ToF
def fill_invalid(z: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """無效格（NaN）用 3×3 鄰格裡有效值的中位數補。回傳 (補好的、哪幾格是補的)。四周都無效的格維持 NaN。"""
    bad = np.isnan(z)
    if not bad.any() or bad.all():
        return z, bad
    pad = np.pad(z, 1, constant_values=np.nan)
    n = z.shape[0]
    around = np.stack([pad[1 + dy:1 + dy + n, 1 + dx:1 + dx + z.shape[1]]
                       for dy in (-1, 0, 1) for dx in (-1, 0, 1) if (dy, dx) != (0, 0)])
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", RuntimeWarning)        # 四周全是 NaN 的格
        med = np.nanmedian(around, axis=0)
    return np.where(bad, med, z).astype(np.float32), bad


class TofFilter:
    """每格一個一維卡爾曼（狀態 = 距離）。協定只送距離、不送 sigma，所以量測雜訊用固定的模型。

    量測雜訊 σ = max(sigma_mm, sigma_rel × 距離)；每秒可能變化 speed_mm_s。
    讀值和估計差超過 max(jump_mm, jump_rel × 距離) 就當成真的換了一個表面，直接重設，邊緣才不會被抹平。
    """

    def __init__(self, sigma_mm: float = 4.0, sigma_rel: float = 0.015, speed_mm_s: float = 150.0,
                 jump_mm: float = 40.0, jump_rel: float = 0.12):
        self.sigma_mm, self.sigma_rel, self.speed = sigma_mm, sigma_rel, speed_mm_s
        self.jump_mm, self.jump_rel = jump_mm, jump_rel
        self.x: np.ndarray | None = None
        self.p: np.ndarray | None = None
        self.t = 0.0

    def update(self, z_mm: np.ndarray, t: float) -> tuple[np.ndarray, np.ndarray]:
        """z_mm：(8, 8) 垂直距離，0 = 無效。回傳 (濾波並補洞後的 Z，float32、NaN = 不知道；哪幾格可信)。"""
        z = np.asarray(z_mm, dtype=np.float32)
        valid = z > 0
        r = np.maximum(self.sigma_mm, self.sigma_rel * z) ** 2
        if self.x is None:
            x, p = np.where(valid, z, np.nan), r
        else:
            dt = min(max(t - self.t, 0.0), 1.0)
            p_pred = self.p + (self.speed * dt) ** 2
            with np.errstate(invalid="ignore"):
                reset = valid & ~(np.abs(z - self.x) <= np.maximum(self.jump_mm, self.jump_rel * self.x))   # NaN 也算重設
            k = p_pred / (p_pred + r)
            x = np.where(reset, z, self.x + k * (z - self.x))
            p = np.where(reset, r, (1 - k) * p_pred)
            x = np.where(valid, x, np.nan)                 # 這一幀無效就不沿用舊值
        self.x, self.p, self.t = x.astype(np.float32), p.astype(np.float32), t
        filled, was_bad = fill_invalid(self.x)
        return filled, ~was_bad


# ---------------------------------------------------------------- 熱像
def _sum_3x3(a: np.ndarray) -> np.ndarray:
    """每格加上八個鄰格（外面當 0）。照列、欄的順序用單精度相加，和 App 的 fillNaN 算出來一模一樣；cv2.blur 會差在最後一位。"""
    p, (h, w) = np.pad(a, 1), a.shape
    return sum(p[y:y + h, x:x + w] for y in range(3) for x in range(3))


def fill_nan(frame: np.ndarray) -> np.ndarray:
    """壞點（NaN）用 3×3 鄰格的平均補，最多往內補 4 圈；還補不到的用整張的中位數。"""
    out = np.asarray(frame, dtype=np.float32).copy()
    for _ in range(4):
        bad = np.isnan(out)
        if not bad.any():
            return out
        total = _sum_3x3(np.where(bad, np.float32(0), out))
        count = _sum_3x3((~bad).astype(np.float32))
        fix = bad & (count > 0)
        if not fix.any():
            break
        out[fix] = total[fix] / count[fix]
    bad = np.isnan(out)
    if bad.any() and not bad.all():
        out[bad] = np.nanmedian(out)
    return out


class ThermalFilter:
    """顯示用的指數平均：新值佔 alpha。單格變化超過 reset_c 就直接採用新值，移動中的熱源不會拖尾。"""

    def __init__(self, alpha: float = 0.5, reset_c: float = 2.0):
        self.alpha, self.reset_c = alpha, reset_c
        self.smooth: np.ndarray | None = None

    def update(self, frame: np.ndarray) -> np.ndarray:
        raw = fill_nan(frame)
        if self.smooth is None or np.isnan(self.smooth).any():
            self.smooth = raw
        else:
            mixed = self.alpha * raw + (1 - self.alpha) * self.smooth
            self.smooth = np.where(np.abs(raw - self.smooth) > self.reset_c, raw, mixed).astype(np.float32)
        return self.smooth


# ---------------------------------------------------------------- 邊緣引導放大
def range_lut(sigma: float) -> np.ndarray:
    """|差值|（0–255）→ 高斯權重的查表。"""
    return np.exp(-(np.arange(256, dtype=np.float32) ** 2) / (2 * sigma * sigma)).astype(np.float32)


class JointUpsampler:
    """Joint bilateral upsampling（Kopf 等，2007），低解析度 → 全解析度。

    每個輸出像素 p 取低解析度上最近那一格周圍 (2r+1)² 個樣本 q：
      權重 = 位置的高斯（σ_s，單位是低解析度的格）× 每一張引導圖的高斯（全解析度的 p 和低解析度的 q 比）
    引導圖都是 uint8，相似度用查表，所以整個運算只有 OpenCV 的整張陣列運算。
    """

    def __init__(self, size: tuple[int, int], low: tuple[int, int], radius: int = 1, sigma_s: float = 1.0):
        self.size, self.low, self.r = size, low, radius
        (W, H), (w, h) = size, low
        fx = (np.arange(W) + 0.5) * w / W - 0.5            # 輸出像素在低解析度上的座標
        fy = (np.arange(H) + 0.5) * h / H - 0.5
        ix = np.minimum(np.floor(np.arange(W) * w / W), w - 1)   # cv2.resize 最近鄰取的那一格
        iy = np.minimum(np.floor(np.arange(H) * h / H), h - 1)
        self.taps = []
        for dy in range(-radius, radius + 1):
            wy = np.exp(-((fy - (iy + dy)) ** 2) / (2 * sigma_s ** 2))
            for dx in range(-radius, radius + 1):
                wx = np.exp(-((fx - (ix + dx)) ** 2) / (2 * sigma_s ** 2))
                self.taps.append((dy, dx, (wy[:, None] * wx[None, :]).astype(np.float32)))
        self._w = np.empty((H, W), np.float32)
        self._g = np.empty((H, W), np.float32)
        self._d = np.empty((H, W), np.uint8)
        self._u8 = np.empty((H, W), np.uint8)
        self._f = np.empty((H, W), np.float32)

    def run(self, layers: list[np.ndarray], guides: list[tuple[np.ndarray, np.ndarray, np.ndarray]]) -> list[np.ndarray]:
        """layers：低解析度 float32，回傳每一層的 Σ 權重 × 樣本（全解析度）。要得到加權平均，
        就多放一層「權重」再相除。guides：[(全解析度 uint8, 低解析度 uint8, 查表)]。畫面外的樣本權重為 0。"""
        r, (W, H), (w, h) = self.r, self.size, self.low
        pads = [cv2.copyMakeBorder(np.ascontiguousarray(a, dtype=np.float32), r, r, r, r, cv2.BORDER_CONSTANT, value=0) for a in layers]
        gpads = [cv2.copyMakeBorder(g[1], r, r, r, r, cv2.BORDER_REPLICATE) for g in guides]
        acc = [np.zeros((H, W), np.float32) for _ in layers]
        same = (W, H) == (w, h)                                # 同樣大小（只做濾波，不放大）就不必 resize
        for dy, dx, ws in self.taps:
            ys, xs = slice(r + dy, r + dy + h), slice(r + dx, r + dx + w)
            wgt = ws
            for (full, _, lut), gp in zip(guides, gpads):
                near = gp[ys, xs] if same else cv2.resize(gp[ys, xs], (W, H), dst=self._u8, interpolation=cv2.INTER_NEAREST)
                cv2.absdiff(full, near, dst=self._d)
                cv2.LUT(self._d, lut, dst=self._g)
                cv2.multiply(wgt, self._g, dst=self._w)
                wgt = self._w
            for a, p in zip(acc, pads):
                near = p[ys, xs] if same else cv2.resize(p[ys, xs], (W, H), dst=self._f, interpolation=cv2.INTER_NEAREST)
                cv2.accumulateProduct(wgt, near, a)
        return acc
