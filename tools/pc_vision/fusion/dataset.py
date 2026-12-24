"""融合用的資料集：把相機、ToF、熱像三路資料連同「收到的時間」存成一個資料夾，之後可以離線重播。

資料夾內容
  meta.json      {"version": 1, "source": "glove" | "synth", "created": "...", "notes": "...", "calib": {...}（可省略）}
  events.jsonl   一行一筆，依收到的順序：
                   {"k": "rgb", "t": 12.345, "file": "rgb/000001.jpg", "frame_id": 1234, "capture_ms": 987654}
                   {"k": "tof", "t": 12.350, "d": [64 個 mm，0 = 無效]}
                   {"k": "thermal", "t": 12.400, "c100": [768 個 ℃×100，-32768 = 無效]}
  rgb/           JPEG 原檔（收到什麼就存什麼，不重新壓縮）
  truth/         只有合成資料才有的標準答案（.npy），檔名自訂，記在 meta.json 的 "truth"

時間 t：秒。實際錄製時是電腦的 time.monotonic()；合成資料是模擬時間。只保證同一個資料集內可以互相比較。
陣列方向都依 PROTOCOL.md 第 7.9 節（列優先、index 0 在左上角）。

記憶體中的格式（Event.data）
  rgb      (高, 寬, 3) uint8，BGR
  tof      (8, 8) uint16，mm，0 = 無效
  thermal  (24, 32) float32，℃，NaN = 無效
"""
from __future__ import annotations

import json
import os
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterator

import cv2
import numpy as np

VERSION = 1
TEMP_INVALID = -32768
# 資料集預設放 D 槽（C 槽空間不足）。可以用環境變數改。
DATA_DIR = Path(os.environ.get("TOUCHSENSE_FUSION_DATA", r"D:\TouchSense\fusion"))


@dataclass
class Event:
    kind: str                 # "rgb"、"tof"、"thermal"
    t: float                  # 收到的時間（秒）
    data: np.ndarray
    meta: dict = field(default_factory=dict)   # rgb：frame_id、capture_ms、file


def thermal_from_c100(values) -> np.ndarray:
    a = np.asarray(values, dtype=np.int32).reshape(24, 32)
    out = a.astype(np.float32) / 100.0
    out[a == TEMP_INVALID] = np.nan
    return out


def thermal_to_c100(temp_c: np.ndarray) -> list[int]:
    a = np.asarray(temp_c, dtype=np.float32).reshape(-1)
    out = np.where(np.isnan(a), TEMP_INVALID, np.clip(np.round(a * 100.0), -32767, 32767)).astype(np.int32)
    return [int(v) for v in out]


class Writer:
    """寫出一個資料集。用法：with Writer(path, source="glove") as w: w.add_rgb(...)"""

    def __init__(self, path: str | Path, source: str, notes: str = "", calib: dict | None = None):
        self.path = Path(path)
        (self.path / "rgb").mkdir(parents=True, exist_ok=True)
        self.meta = {"version": VERSION, "source": source, "created": time.strftime("%Y-%m-%d %H:%M:%S"),
                     "notes": notes, "truth": {}}
        if calib is not None:
            self.meta["calib"] = calib
        self._events = open(self.path / "events.jsonl", "w", encoding="utf-8")
        self.counts = {"rgb": 0, "tof": 0, "thermal": 0}

    def _line(self, obj: dict) -> None:
        self._events.write(json.dumps(obj, separators=(",", ":")) + "\n")
        self.counts[obj["k"]] += 1

    def add_rgb(self, t: float, jpeg: bytes, frame_id: int | None = None, capture_ms: int | None = None) -> None:
        name = f"rgb/{self.counts['rgb'] + 1:06d}.jpg"
        (self.path / name).write_bytes(jpeg)
        self._line({"k": "rgb", "t": round(float(t), 4), "file": name, "frame_id": frame_id, "capture_ms": capture_ms})

    def add_rgb_image(self, t: float, bgr: np.ndarray, quality: int = 90, **meta) -> None:
        ok, buf = cv2.imencode(".jpg", bgr, [cv2.IMWRITE_JPEG_QUALITY, quality])
        if not ok:
            raise ValueError("JPEG 編碼失敗")
        self.add_rgb(t, buf.tobytes(), **meta)

    def add_tof(self, t: float, dist_mm) -> None:
        d = np.asarray(dist_mm).reshape(-1)
        if d.size != 64:
            raise ValueError(f"ToF 要 64 格，收到 {d.size}")
        self._line({"k": "tof", "t": round(float(t), 4), "d": [int(v) for v in d]})

    def add_thermal(self, t: float, temp_c: np.ndarray) -> None:
        """temp_c：(24, 32) 的 ℃，NaN = 無效。"""
        if np.asarray(temp_c).size != 768:
            raise ValueError(f"熱像要 768 格，收到 {np.asarray(temp_c).size}")
        self._line({"k": "thermal", "t": round(float(t), 4), "c100": thermal_to_c100(temp_c)})

    def add_thermal_c100(self, t: float, c100) -> None:
        """c100：768 個 ℃×100 的整數（THERMAL_FRAME 的原始內容）。"""
        self.add_thermal(t, thermal_from_c100(c100))

    def add_truth(self, name: str, array: np.ndarray, note: str = "") -> None:
        """合成資料的標準答案，存成 truth/<name>.npy。"""
        (self.path / "truth").mkdir(exist_ok=True)
        np.save(self.path / "truth" / f"{name}.npy", array)
        self.meta["truth"][name] = note

    def close(self) -> None:
        if not self._events.closed:
            self._events.close()
            self.meta["counts"] = dict(self.counts)
            (self.path / "meta.json").write_text(json.dumps(self.meta, ensure_ascii=False, indent=2), encoding="utf-8")

    def __enter__(self) -> "Writer":
        return self

    def __exit__(self, *exc) -> None:
        self.close()


def read_meta(path: str | Path) -> dict:
    meta = json.loads((Path(path) / "meta.json").read_text(encoding="utf-8"))
    if meta.get("version") != VERSION:
        raise ValueError(f"資料集版本是 {meta.get('version')}，這個程式只認得 {VERSION}")
    return meta


def read(path: str | Path, decode: bool = True) -> Iterator[Event]:
    """依收到的順序讀回每一筆。decode=False 時 rgb 的 data 是 JPEG 位元組組成的一維 uint8 陣列。"""
    path = Path(path)
    read_meta(path)
    with open(path / "events.jsonl", encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            o = json.loads(line)
            k, t = o["k"], float(o["t"])
            if k == "rgb":
                raw = np.frombuffer((path / o["file"]).read_bytes(), dtype=np.uint8)
                img = cv2.imdecode(raw, cv2.IMREAD_COLOR) if decode else raw
                if img is None:
                    raise ValueError(f"解不開 {o['file']}")
                yield Event("rgb", t, img, {"frame_id": o.get("frame_id"), "capture_ms": o.get("capture_ms"), "file": o["file"]})
            elif k == "tof":
                yield Event("tof", t, np.asarray(o["d"], dtype=np.uint16).reshape(8, 8))
            elif k == "thermal":
                yield Event("thermal", t, thermal_from_c100(o["c100"]))
            else:
                raise ValueError(f"不認得的資料種類：{k}")


def read_truth(path: str | Path, name: str) -> np.ndarray:
    return np.load(Path(path) / "truth" / f"{name}.npy")
