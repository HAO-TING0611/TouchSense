"""相機內參校正（Zhang 棋盤格法）：從一個資料夾的照片或一個資料集，求焦距、主點、畸變，寫進校正檔的 camera 那一段。

    python -m fusion.calib_camera D:\\TouchSense\\fusion\\data\\chess --cols 9 --rows 6 --square-mm 25

--cols、--rows 是「內角點」的數目（10 × 7 格的棋盤是 9 × 6）。座標值 = 像素索引，和 calib.py、OpenCV 相同。
拍的時候讓棋盤出現在畫面各處（含四個角落）、有近有遠、有傾斜，至少 10 張，建議 15–20 張。
"""
from __future__ import annotations

import argparse
import math
import shutil
import sys
from pathlib import Path
from typing import Iterator

import cv2
import numpy as np

from . import dataset
from .calib import Calib, Camera

CALIB_PATH = dataset.DATA_DIR / "calib.json"
IMAGE_TYPES = (".jpg", ".jpeg", ".png", ".bmp")


def load_calib(path: str | Path) -> Calib:
    """讀校正檔；還沒有這個檔就從 CAD 預設值開始。"""
    return Calib.load(path) if Path(path).exists() else Calib.nominal()


def save_calib(calib: Calib, path: str | Path) -> None:
    """寫校正檔。原本有檔案就先留一份 .bak。"""
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        shutil.copyfile(path, path.with_name(path.name + ".bak"))
    calib.save(path)


def images(source: str | Path) -> Iterator[tuple[str, np.ndarray]]:
    """source 是資料集就走訪裡面的相機幀，否則走訪資料夾裡的圖檔。交出（名稱, 灰階圖）。"""
    source = Path(source)
    if (source / "meta.json").exists():
        for ev in dataset.read(source):
            if ev.kind == "rgb":
                yield ev.meta["file"], cv2.cvtColor(ev.data, cv2.COLOR_BGR2GRAY)
        return
    for f in sorted(p for p in source.iterdir() if p.suffix.lower() in IMAGE_TYPES):
        gray = cv2.imdecode(np.frombuffer(f.read_bytes(), np.uint8), cv2.IMREAD_GRAYSCALE)   # 路徑有中文也讀得到
        if gray is not None:
            yield f.name, gray


def find_corners(gray: np.ndarray, pattern: tuple[int, int]) -> np.ndarray | None:
    """棋盤格內角點，(N, 2) float32，順序由 OpenCV 決定；找不到回傳 None。"""
    flags = cv2.CALIB_CB_ADAPTIVE_THRESH | cv2.CALIB_CB_NORMALIZE_IMAGE | cv2.CALIB_CB_FAST_CHECK
    ok, corners = cv2.findChessboardCorners(gray, pattern, flags=flags)
    if not ok:
        return None
    stop = (cv2.TERM_CRITERIA_EPS | cv2.TERM_CRITERIA_MAX_ITER, 30, 0.01)
    return cv2.cornerSubPix(gray, corners, (5, 5), (-1, -1), stop).reshape(-1, 2)


def collect(source: str | Path, pattern: tuple[int, int], min_move: float = 10.0, log=print):
    """找出可用的畫面。和上一張可用畫面相比，角點平均移動不到 min_move 像素的不要（影片裡幾乎一樣的畫面）。"""
    views, names, size, total = [], [], None, 0
    for name, gray in images(source):
        total += 1
        if size is None:
            size = (gray.shape[1], gray.shape[0])
        elif size != (gray.shape[1], gray.shape[0]):
            raise ValueError(f"{name} 的大小是 {gray.shape[1]}×{gray.shape[0]}，和前面的 {size[0]}×{size[1]} 不同")
        corners = find_corners(gray, pattern)
        if corners is None:
            continue
        if views and np.linalg.norm(corners - views[-1], axis=1).mean() < min_move:
            continue
        views.append(corners)
        names.append(name)
    log(f"{total} 張裡有 {len(views)} 張可用")
    return views, names, size


def calibrate(views: list[np.ndarray], pattern: tuple[int, int], square_mm: float, size: tuple[int, int], k3: bool = False):
    """回傳（Camera, RMS 重投影誤差 px, 每張的誤差 px, 用到的是哪幾張）。

    誤差特別大的畫面（超過中位數 3 倍且超過 1 px，多半是晃到）拿掉後重算一次。
    """
    cols, rows = pattern
    board = np.zeros((cols * rows, 3), np.float32)
    board[:, :2] = np.mgrid[0:cols, 0:rows].T.reshape(-1, 2) * square_mm
    flags = 0 if k3 else cv2.CALIB_FIX_K3

    def run(index):
        pts = [views[i].reshape(-1, 1, 2).astype(np.float32) for i in index]
        rms, K, dist, rvecs, tvecs = cv2.calibrateCamera([board] * len(pts), pts, size, None, None, flags=flags)
        errors = []
        for p, r, t in zip(pts, rvecs, tvecs):
            back = cv2.projectPoints(board, r, t, K, dist)[0]
            errors.append(float(np.sqrt(((back - p) ** 2).sum(axis=2).mean())))
        return rms, K, dist, np.array(errors)

    used = list(range(len(views)))
    rms, K, dist, errors = run(used)
    keep = errors <= max(1.0, 3 * float(np.median(errors)))
    if not keep.all() and keep.sum() >= 3:
        used = [i for i, k in zip(used, keep) if k]
        rms, K, dist, errors = run(used)
    camera = Camera(size=(int(size[0]), int(size[1])), fx=float(K[0, 0]), fy=float(K[1, 1]), cx=float(K[0, 2]), cy=float(K[1, 2]),
                    dist=[float(v) for v in dist.ravel()[:5]], nominal=False)
    return camera, float(rms), errors, used


def fov_deg(camera: Camera) -> tuple[float, float]:
    """水平、垂直視角（度），量到畫面邊緣，畸變算在內。"""
    w, h = camera.size
    edge = np.array([[[-0.5, camera.cy]], [[w - 0.5, camera.cy]], [[camera.cx, -0.5]], [[camera.cx, h - 0.5]]], np.float64)
    n = cv2.undistortPoints(edge, camera.K(), np.array(camera.dist)).reshape(-1, 2)
    return (math.degrees(math.atan(n[1, 0]) - math.atan(n[0, 0])), math.degrees(math.atan(n[3, 1]) - math.atan(n[2, 1])))


def coverage(views: list[np.ndarray], size: tuple[int, int]) -> tuple[float, float]:
    """所有角點合起來佔了畫面寬、高的多少（0–1）。太小的話畸變和主點求不準。"""
    pts = np.concatenate(views)
    return (float(np.ptp(pts[:, 0]) / size[0]), float(np.ptp(pts[:, 1]) / size[1]))


def main(argv=None) -> int:
    a = argparse.ArgumentParser(description="棋盤格校正相機內參")
    a.add_argument("source", type=Path, help="放照片的資料夾，或用 fusion.record 錄的資料集")
    a.add_argument("--cols", type=int, default=9, help="每一列的內角點數（預設 9）")
    a.add_argument("--rows", type=int, default=6, help="每一行的內角點數（預設 6）")
    a.add_argument("--square-mm", type=float, default=25.0, help="一格的邊長 mm（只影響棋盤的距離，不影響內參）")
    a.add_argument("--min-move", type=float, default=10.0, help="和上一張可用畫面至少要差幾個像素")
    a.add_argument("--k3", action="store_true", help="連 k3 一起求（廣角鏡頭才需要）")
    a.add_argument("--calib", type=Path, default=CALIB_PATH, help="校正檔")
    a.add_argument("--dry-run", action="store_true", help="只印結果，不寫檔")
    a = a.parse_args(argv)

    pattern = (a.cols, a.rows)
    views, names, size = collect(a.source, pattern, a.min_move)
    if len(views) < 3:
        print(f"可用的畫面不到 3 張，沒辦法校正。確認 --cols {a.cols} --rows {a.rows} 是內角點數，棋盤要整個在畫面裡")
        return 1
    camera, rms, errors, used = calibrate(views, pattern, a.square_mm, size, a.k3)
    if len(used) < len(views):
        print(f"拿掉誤差太大的 {len(views) - len(used)} 張：" + "、".join(names[i] for i in range(len(views)) if i not in used))
    h, v = fov_deg(camera)
    cover = coverage([views[i] for i in used], size)
    print(f"用了 {len(used)} 張，RMS 重投影誤差 {rms:.3f} px（最差的一張 {errors.max():.3f} px：{names[used[int(errors.argmax())]]}）")
    print(f"fx {camera.fx:.2f}　fy {camera.fy:.2f}　cx {camera.cx:.2f}　cy {camera.cy:.2f}　（{size[0]}×{size[1]}）")
    print("畸變 k1 k2 p1 p2 k3：" + "　".join(f"{d:+.4f}" for d in camera.dist))
    print(f"水平視角 {h:.1f}°，垂直視角 {v:.1f}°")
    if len(used) < 10:
        print(f"注意：可用的畫面只有 {len(used)} 張，少於 10 張，結果不可靠")
    if rms > 1.0:
        print(f"注意：RMS {rms:.2f} px 超過 1 px。檢查棋盤有沒有平、畫面有沒有晃、內角點數有沒有填對")
    if min(cover) < 0.6:
        print(f"注意：角點只涵蓋畫面寬的 {cover[0]:.0%}、高的 {cover[1]:.0%}。棋盤要拍到畫面邊緣和角落，畸變才求得準")
    if a.dry_run:
        print("--dry-run：沒有寫檔")
        return 0
    calib = load_calib(a.calib)
    calib.camera = camera
    save_calib(calib, a.calib)
    print(f"已寫入 {a.calib} 的 camera")
    return 0


if __name__ == "__main__":
    sys.exit(main())
