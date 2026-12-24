"""融合用的校正參數（單一來源）。電腦工具和 App 共用同一份 JSON，欄位改動時兩邊要一起改。

座標定義
  畫面座標：依 PROTOCOL.md 第 7.9 節，x 向右、y 向下、原點在左上角，陣列列優先。
  座標值 = 索引：第 r 列第 c 欄那一格的中心在 (x, y) = (c, r)。相機、ToF、熱像都用這個定義（和 OpenCV 相同）。
  相機座標 C：原點在相機光心，x 向右、y 向下、z 向前，單位 mm。
  感測器 S（ToF、熱像）到相機：P_C = R · P_S + t_mm。t_mm 就是感測器原點在相機座標裡的位置。
  反過來：P_S = Rᵀ · (P_C − t_mm)。

投影模型（P = (X, Y, Z) 在該感測器自己的座標）
  pinhole：     u = fx · X / Z + cx，v = fy · Y / Z + cy
  equidistant： θ = atan2(√(X² + Y²), Z)，φ = atan2(Y, X)，u = cx + fx · θ · cos φ，v = cy + fy · θ · sin φ（fx、fy 單位是格/弧度）
  相機：pinhole 加 OpenCV 畸變係數 dist = (k1, k2, p1, p2, k3)。
  ToF：pinhole，fx = (欄數 ÷ 2) ÷ tan(水平視角 ÷ 2)，主點在 (3.5, 3.5)。radial = False 表示讀值是垂直距離 Z；
        True 表示讀值是斜距，要先乘上該格視線和光軸夾角的 cos。

nominal = True 代表這一段是由 CAD 和規格書推出來的預設值，還沒有用實物校正。
"""
from __future__ import annotations

import json
import math
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np

VERSION = 1
TOF_N = 8                      # ToF 8 × 8
THERMAL_W, THERMAL_H = 32, 24  # 熱像 32 × 24


def _eye() -> list[list[float]]:
    return [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]]


@dataclass
class Camera:
    size: tuple[int, int] = (640, 480)          # 校正時的影像寬、高
    fx: float = 554.26                          # 預設值：水平視角 60°（尚未校正）
    fy: float = 554.26
    cx: float = 319.5
    cy: float = 239.5
    dist: list[float] = field(default_factory=lambda: [0.0] * 5)
    nominal: bool = True

    def K(self, size: tuple[int, int] | None = None) -> np.ndarray:
        """3×3 內參矩陣。size 和校正時不同就照比例換算。"""
        sx = sy = 1.0
        if size is not None and tuple(size) != tuple(self.size):
            sx, sy = size[0] / self.size[0], size[1] / self.size[1]
        return np.array([[self.fx * sx, 0.0, (self.cx + 0.5) * sx - 0.5],
                         [0.0, self.fy * sy, (self.cy + 0.5) * sy - 0.5],
                         [0.0, 0.0, 1.0]])


@dataclass
class Tof:
    fov_deg: tuple[float, float] = (45.0, 45.0)  # 水平、垂直視角（ST 資料手冊）
    radial: bool = False                         # 讀值是不是斜距（用平牆測試確認）
    R: list[list[float]] = field(default_factory=_eye)
    t_mm: list[float] = field(default_factory=lambda: [-41.42, -0.76, 0.0])   # CAD：在相機左邊 41.42、上方 0.76
    nominal: bool = True

    @property
    def fx(self) -> float:
        return (TOF_N / 2) / math.tan(math.radians(self.fov_deg[0]) / 2)

    @property
    def fy(self) -> float:
        return (TOF_N / 2) / math.tan(math.radians(self.fov_deg[1]) / 2)

    @property
    def cx(self) -> float:
        return (TOF_N - 1) / 2

    @property
    def cy(self) -> float:
        return (TOF_N - 1) / 2


@dataclass
class Thermal:
    model: str = "equidistant"                   # "equidistant" 或 "pinhole"
    fx: float = THERMAL_W / math.radians(110.0)  # 預設值：110° 平均分給 32 格（格/弧度）
    fy: float = THERMAL_H / math.radians(75.0)   # 75° 平均分給 24 格
    cx: float = (THERMAL_W - 1) / 2
    cy: float = (THERMAL_H - 1) / 2
    R: list[list[float]] = field(default_factory=_eye)
    t_mm: list[float] = field(default_factory=lambda: [-41.42, 14.24, 0.0])   # CAD：在相機左邊 41.42、下方 14.24
    nominal: bool = True


@dataclass
class Calib:
    camera: Camera = field(default_factory=Camera)
    tof: Tof = field(default_factory=Tof)
    thermal: Thermal = field(default_factory=Thermal)
    # 各路資料「收到的時間」要減掉多少秒才是取樣時間（遮擋測試量出來的固定延遲）
    latency_s: dict[str, float] = field(default_factory=lambda: {"rgb": 0.0, "tof": 0.0, "thermal": 0.0})

    @staticmethod
    def nominal() -> "Calib":
        """由 CAD（麵包板版 wearable_layout.head_windows）和規格書推出來的預設值。"""
        return Calib()

    def to_dict(self) -> dict:
        cam, tof, th = self.camera, self.tof, self.thermal
        return {
            "version": VERSION,
            "camera": {"size": list(cam.size), "fx": cam.fx, "fy": cam.fy, "cx": cam.cx, "cy": cam.cy,
                       "dist": list(cam.dist), "nominal": cam.nominal},
            "tof": {"fov_deg": list(tof.fov_deg), "radial": tof.radial, "R": tof.R, "t_mm": list(tof.t_mm),
                    "nominal": tof.nominal},
            "thermal": {"model": th.model, "fx": th.fx, "fy": th.fy, "cx": th.cx, "cy": th.cy, "R": th.R,
                        "t_mm": list(th.t_mm), "nominal": th.nominal},
            "latency_s": dict(self.latency_s),
        }

    @staticmethod
    def from_dict(d: dict) -> "Calib":
        if d.get("version") != VERSION:
            raise ValueError(f"校正檔版本是 {d.get('version')}，這個程式只認得 {VERSION}")
        c, t, h = d["camera"], d["tof"], d["thermal"]
        if h["model"] not in ("equidistant", "pinhole"):
            raise ValueError(f"不認得的熱像投影模型：{h['model']}")
        return Calib(
            camera=Camera(size=(int(c["size"][0]), int(c["size"][1])), fx=c["fx"], fy=c["fy"], cx=c["cx"], cy=c["cy"],
                          dist=[float(v) for v in c["dist"]], nominal=bool(c.get("nominal", False))),
            tof=Tof(fov_deg=(t["fov_deg"][0], t["fov_deg"][1]), radial=bool(t["radial"]), R=t["R"],
                    t_mm=[float(v) for v in t["t_mm"]], nominal=bool(t.get("nominal", False))),
            thermal=Thermal(model=h["model"], fx=h["fx"], fy=h["fy"], cx=h["cx"], cy=h["cy"], R=h["R"],
                            t_mm=[float(v) for v in h["t_mm"]], nominal=bool(h.get("nominal", False))),
            latency_s={k: float(v) for k, v in d.get("latency_s", {}).items()} or {"rgb": 0.0, "tof": 0.0, "thermal": 0.0},
        )

    def save(self, path: str | Path) -> None:
        Path(path).write_text(json.dumps(self.to_dict(), ensure_ascii=False, indent=2), encoding="utf-8")

    @staticmethod
    def load(path: str | Path) -> "Calib":
        return Calib.from_dict(json.loads(Path(path).read_text(encoding="utf-8")))
