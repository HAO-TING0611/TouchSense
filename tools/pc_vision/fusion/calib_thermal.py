"""熱像對相機的校正：用幾組對應點（相機像素 u, v、深度 mm、熱像座標 x, y）求熱像儀的角度，必要時連焦距和主點一起求。

    python -m fusion.calib_thermal --from-dataset D:\\TouchSense\\fusion\\data\\cup_far --depth-mm 1500   先用滑鼠點出對應點再擬合
    python -m fusion.calib_thermal points.csv --fit all                                                  直接用 CSV 裡的點

模型和 calib.py 開頭寫的一樣：P_C = Z · K⁻¹ · [u, v, 1]，P_M = Rᵀ · (P_C − t)，再用 equidistant 或 pinhole 投影。
熱像儀的位置 thermal.t_mm 用 CAD 的值，不擬合。深度 Z 是沿相機光軸的垂直距離。

--fit rotation  只求三個角度，至少 3 點。先用 1.5 m 以外的熱水杯做這一步。
--fit all       角度加 fx、fy、cx、cy，至少 9 點，要散布在畫面各處、而且有遠有近。
                主點和角度在相機視野內幾乎分不開（主點偏 1 格和轉 3° 的效果很像），所以主點多一個弱約束，
                把它拉向陣列中心。這種方式求出來的角度和主點要合起來看，個別的數字不一定是真的安裝角度。

CSV：一列一點，欄位 u,v,depth_mm,x,y；第一列可以是標題，# 開頭的是註解。u、v 用校正檔裡相機的影像大小。
"""
from __future__ import annotations

import argparse
import csv
import math
import sys
from pathlib import Path

import cv2
import numpy as np

from . import dataset
from .calib import THERMAL_H, THERMAL_W, Calib, Thermal
from .calib_camera import CALIB_PATH, load_calib, save_calib

POINTS_PATH = dataset.DATA_DIR / "thermal_points.csv"
COLUMNS = ("u", "v", "depth_mm", "x", "y")
CENTER_PRIOR = 0.1       # --fit all：主點離陣列中心 1 格，算成 0.1 格的殘差（量測誤差約 0.1 格、主點偏差約 1 格以內）


# ---------------------------------------------------------------- 模型
def project(th: Thermal, K: np.ndarray, uvz: np.ndarray) -> np.ndarray:
    """相機像素（已去畸變）和深度 (N, 3) → 熱像座標 (N, 2)。"""
    uvz = np.asarray(uvz, float)
    rays = np.linalg.solve(K, np.column_stack([uvz[:, 0], uvz[:, 1], np.ones(len(uvz))]).T).T
    p = (uvz[:, 2:3] * rays - np.asarray(th.t_mm, float)) @ np.asarray(th.R, float)   # 列向量寫法的 Rᵀ · (P_C − t)
    X, Y, Z = p.T
    if th.model == "pinhole":
        return np.column_stack([th.fx * X / Z + th.cx, th.fy * Y / Z + th.cy])
    theta, phi = np.arctan2(np.hypot(X, Y), Z), np.arctan2(Y, X)
    return np.column_stack([th.cx + th.fx * theta * np.cos(phi), th.cy + th.fy * theta * np.sin(phi)])


def undistort(calib: Calib, uv: np.ndarray) -> np.ndarray:
    """相機像素去畸變（畸變係數全是 0 就原樣傳回）。"""
    uv = np.asarray(uv, float).reshape(-1, 2)
    if not any(calib.camera.dist):
        return uv
    K = calib.camera.K()
    return cv2.undistortPoints(uv.reshape(-1, 1, 2), K, np.array(calib.camera.dist), P=K).reshape(-1, 2)


def least_squares(f, p0, steps: int = 100):
    """Levenberg–Marquardt，Jacobian 用中央差分。f(p) 回傳殘差向量；回傳（p, 殘差）。"""
    p = np.asarray(p0, float)
    r = f(p)
    cost, lam = r @ r, 1e-3
    for _ in range(steps):
        J = np.empty((r.size, p.size))
        for k in range(p.size):
            d = np.zeros_like(p)
            d[k] = 1e-6 * max(1.0, abs(p[k]))
            J[:, k] = (f(p + d) - f(p - d)) / (2 * d[k])
        A, g = J.T @ J, J.T @ r
        while True:
            step = np.linalg.solve(A + lam * np.diag(np.diag(A)) + 1e-12 * np.eye(p.size), -g)
            r2 = f(p + step)
            if r2 @ r2 < cost or lam > 1e8:
                break
            lam *= 10
        if not r2 @ r2 < cost:
            break                                          # 找不到更好的了
        gain = cost - r2 @ r2
        p, r, cost, lam = p + step, r2, r2 @ r2, lam / 10
        if gain < 1e-14 * max(cost, 1e-14) or np.abs(step).max() < 1e-12:
            break
    return p, r


def check_points(points: np.ndarray, size: tuple[int, int], mode: str) -> None:
    """點數和分布不夠就丟 ValueError，免得擬合出沒有意義的數字。"""
    need = 3 if mode == "rotation" else 9
    if len(points) < need:
        raise ValueError(f"--fit {mode} 至少要 {need} 點，現在只有 {len(points)} 點")
    if (points[:, 2] <= 0).any():
        raise ValueError("depth_mm 必須大於 0")
    if mode == "all":
        spread = np.ptp(points[:, 0]) / size[0], np.ptp(points[:, 1]) / size[1]
        if min(spread) < 0.4:
            raise ValueError(f"點只涵蓋畫面寬的 {spread[0]:.0%}、高的 {spread[1]:.0%}，--fit all 要散布到 40% 以上；不然改用 --fit rotation")
        if points[:, 2].max() < 1.5 * points[:, 2].min():
            raise ValueError("--fit all 要有遠有近（最遠至少是最近的 1.5 倍）；只有一種距離時改用 --fit rotation")


def fit(points, calib: Calib, mode: str = "rotation", model: str | None = None):
    """回傳（新的 Thermal, 每點殘差 (N, 2) 格, RMS 格, 校正前的 RMS 格）。points：(N, 5) 的 u, v, depth_mm, x, y。"""
    points = np.asarray(points, float).reshape(-1, 5)
    if mode not in ("rotation", "all"):
        raise ValueError(f"不認得的擬合方式：{mode}")
    check_points(points, calib.camera.size, mode)
    start = calib.thermal
    model = model or start.model
    K = calib.camera.K()
    uvz = np.column_stack([undistort(calib, points[:, :2]), points[:, 2]])
    target = points[:, 3:5]
    center = np.array([(THERMAL_W - 1) / 2, (THERMAL_H - 1) / 2])

    def thermal(p) -> Thermal:
        fx, fy, cx, cy = p[3:7] if mode == "all" else (start.fx, start.fy, start.cx, start.cy)
        return Thermal(model=model, fx=float(fx), fy=float(fy), cx=float(cx), cy=float(cy),
                       R=cv2.Rodrigues(np.asarray(p[:3], float))[0].tolist(), t_mm=list(start.t_mm), nominal=False)

    def residual(p):
        r = (project(thermal(p), K, uvz) - target).ravel()
        return np.concatenate([r, CENTER_PRIOR * (p[5:7] - center)]) if mode == "all" else r

    p0 = cv2.Rodrigues(np.asarray(start.R, float))[0].ravel()
    if mode == "all":
        p0 = np.concatenate([p0, [start.fx, start.fy, start.cx, start.cy]])
    before = (project(thermal(p0), K, uvz) - target)
    p, _ = least_squares(residual, p0)
    out = thermal(p)
    res = project(out, K, uvz) - target
    return out, res, float(np.sqrt((res ** 2).sum(axis=1).mean())), float(np.sqrt((before ** 2).sum(axis=1).mean()))


def angles_deg(R) -> np.ndarray:
    """旋轉向量的三個分量（度）：繞 x 軸（上下傾）、繞 y 軸（左右偏）、繞 z 軸（滾轉）。"""
    return np.degrees(cv2.Rodrigues(np.asarray(R, float))[0].ravel())


# ---------------------------------------------------------------- CSV
def read_points(path: str | Path) -> np.ndarray:
    rows, order = [], range(5)
    with open(path, encoding="utf-8-sig", newline="") as f:
        for row in csv.reader(f):
            row = [c.strip() for c in row]
            if not row or not row[0] or row[0].startswith("#"):
                continue
            if not rows and set(COLUMNS) <= set(row):
                order = [row.index(c) for c in COLUMNS]   # 標題列：之後照欄位名稱取
                continue
            try:
                rows.append([float(row[i]) for i in order])
            except (ValueError, IndexError):
                raise ValueError(f"{path}：看不懂這一列：{','.join(row)}") from None
    return np.array(rows, float).reshape(-1, 5)


def append_points(path: str | Path, rows) -> None:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    new = not path.exists()
    with open(path, "a", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        if new:
            w.writerow(COLUMNS)
        for r in rows:
            w.writerow([f"{v:.2f}" for v in r])


# ---------------------------------------------------------------- 從資料集找對應點
def hot_spot(temp: np.ndarray, min_rise: float = 3.0, window: tuple[int, int, int, int] | None = None):
    """熱點的次格中心 (x, y, 比中位數高幾度)；沒有就回傳 None。

    比中位數高 min_rise 度以上的每一塊各看一次：取最熱那一格周圍、溫度超過「中位數和最高溫的中間」的相連區域，
    用超出的溫度當權重求重心。這個區域碰到邊緣的不要（有一部分在外面，重心會偏；伸進畫面的手指、旁邊的人多半是這種）。
    剩下的取最熱的一塊。
    window = (x0, y0, x1, y1)：只在這個範圍（含邊界）裡找，用來排除相機看不到的熱源。
    """
    if window is not None:
        x0, y0, x1, y1 = window
        s = hot_spot(temp[y0:y1 + 1, x0:x1 + 1], min_rise)
        return None if s is None else (s[0] + x0, s[1] + y0, s[2])
    if not np.isfinite(temp).any():
        return None
    t = np.nan_to_num(temp, nan=-1e9)
    med = float(np.nanmedian(temp))
    count, blobs = cv2.connectedComponents((t > med + min_rise).astype(np.uint8), connectivity=8)
    best = None
    for k in range(1, count):
        inside = np.where(blobs == k, t, -1e9)
        r, c = np.unravel_index(int(inside.argmax()), t.shape)
        half = med + 0.5 * (t[r, c] - med)
        cores = cv2.connectedComponents((inside > half).astype(np.uint8), connectivity=8)[1]
        rows, cols = np.nonzero(cores == cores[r, c])
        if rows.min() == 0 or cols.min() == 0 or rows.max() == t.shape[0] - 1 or cols.max() == t.shape[1] - 1:
            continue
        if best is None or t[r, c] > best[2] + med:
            w = t[rows, cols] - half
            best = float((w * cols).sum() / w.sum()), float((w * rows).sum() / w.sum()), float(t[r, c] - med)
    return best


def tof_depth(grids, calib: Calib) -> float | None:
    """幾幀 ToF 的中央 4×4 區的有效讀值取中位數，當成深度（mm）。讀值是斜距時先換成垂直距離。"""
    g = np.asarray(grids, float).reshape(-1, 8, 8)[:, 2:6, 2:6]
    if calib.tof.radial:
        x, y = (np.arange(2, 6) - calib.tof.cx) / calib.tof.fx, (np.arange(2, 6) - calib.tof.cy) / calib.tof.fy
        g = g / np.sqrt(1 + x[None, :] ** 2 + y[:, None] ** 2)
    return float(np.median(g[g > 0])) if (g > 0).any() else None


def camera_window(calib: Calib, depth_mm: float | None = None, margin: int = 2) -> tuple[int, int, int, int]:
    """相機畫面對到熱像的哪個範圍 (x0, y0, x1, y1)，外加 margin 格（現有的校正可能還不準）。

    視差跟著深度變，所以取一段深度的聯集：知道深度就取它的一半到兩倍，不知道就取 15 cm 到 5 m。
    """
    w, h = calib.camera.size
    edge = undistort(calib, [[u, v] for u in (0, w / 2, w - 1) for v in (0, h / 2, h - 1)])
    depths = (depth_mm / 2, depth_mm * 2) if depth_mm else (150.0, 5000.0)
    xy = np.concatenate([project(calib.thermal, calib.camera.K(), np.column_stack([edge, np.full(len(edge), d)])) for d in depths])
    x0, y0 = np.floor(xy.min(axis=0)).astype(int) - margin
    x1, y1 = np.ceil(xy.max(axis=0)).astype(int) + margin
    return max(0, int(x0)), max(0, int(y0)), min(THERMAL_W - 1, int(x1)), min(THERMAL_H - 1, int(y1))


def candidates(path: str | Path, calib: Calib, depth_mm: float | None = None, min_rise: float = 3.0,
               hold: int = 4, tol: float = 0.5) -> list[dict]:
    """資料集裡熱點停住不動的每一段各出一個候選點。

    只在相機看得到的範圍裡找熱點；連續 hold 幀都在 tol 格以內才算停住。
    每個候選點有：熱像座標（那一段的平均）、深度、時間最接近的相機幀、那一段中間的熱像。時間都先減掉校正檔裡的延遲。
    """
    lag = calib.latency_s
    window = camera_window(calib, depth_mm)
    rgb, tof, spots = [], [], []
    for ev in dataset.read(path, decode=False):
        t = ev.t - lag.get(ev.kind, 0.0)
        if ev.kind == "rgb":
            rgb.append((t, ev.data, ev.meta["file"]))
        elif ev.kind == "tof":
            tof.append((t, ev.data))
        else:
            spots.append((t, hot_spot(ev.data, min_rise, window), ev.data))
    out, run = [], []

    def flush():
        if len(run) < hold or not rgb:
            return
        t0, t1 = run[0][0], run[-1][0]
        x, y, rise = np.mean([s for _, s, _ in run], axis=0)
        mid = (t0 + t1) / 2
        _, jpeg, name = min(rgb, key=lambda f: abs(f[0] - mid))
        grids = [g for t, g in tof if t0 <= t <= t1]
        depth = depth_mm if depth_mm else tof_depth(grids, calib) if grids else None
        out.append({"t": mid, "x": float(x), "y": float(y), "rise": float(rise), "depth_mm": depth, "file": name,
                    "image": cv2.imdecode(jpeg, cv2.IMREAD_COLOR), "thermal": run[len(run) // 2][2]})

    for t, s, frame in spots:
        if s is not None and run and math.hypot(*(np.mean([q[:2] for _, q, _ in run], axis=0) - s[:2])) <= tol:
            run.append((t, s, frame))
            continue
        flush()
        run = [(t, s, frame)] if s is not None else []
    flush()
    return out


def preview(c: dict) -> np.ndarray:
    """給使用者看的畫面：左邊是相機幀（座標不變），右邊貼一張放大的熱像，十字是找到的熱點（確認它真的是要點的那個熱源）。"""
    image = c["image"]
    t = np.nan_to_num(c["thermal"], nan=float(np.nanmin(c["thermal"])))
    k = 6
    small = cv2.applyColorMap(cv2.normalize(t, None, 0, 255, cv2.NORM_MINMAX).astype(np.uint8), cv2.COLORMAP_INFERNO)
    small = cv2.resize(small, None, fx=k, fy=k, interpolation=cv2.INTER_NEAREST)
    at = (round((c["x"] + 0.5) * k), round((c["y"] + 0.5) * k))
    cv2.drawMarker(small, at, (0, 0, 0), cv2.MARKER_CROSS, 16, 3)           # 黑底白線，什麼顏色上面都看得到
    cv2.drawMarker(small, at, (255, 255, 255), cv2.MARKER_CROSS, 14, 1)
    side = np.zeros((max(image.shape[0], small.shape[0]), small.shape[1], 3), np.uint8)
    side[:small.shape[0]] = small
    out = np.zeros((side.shape[0], image.shape[1] + side.shape[1], 3), np.uint8)
    out[:image.shape[0], :image.shape[1]] = image
    out[:, image.shape[1]:] = side
    return out


def click_point(image: np.ndarray, text: str, width: int):
    """開一個視窗讓使用者點熱源在相機畫面裡的位置（只收左邊 width 像素以內的點擊）。

    回傳 (u, v)；按空白鍵跳過回傳 None；按 q 或 Esc 結束回傳 "quit"。
    """
    picked = []
    shown = image.copy()
    cv2.putText(shown, text, (8, 22), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (0, 255, 255), 2)
    cv2.putText(shown, "click: hot object   space: skip   q: finish", (8, shown.shape[0] - 10), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (0, 255, 255), 1)
    cv2.namedWindow("calib_thermal")
    cv2.setMouseCallback("calib_thermal", lambda e, x, y, *_: picked.append((x, y)) if e == cv2.EVENT_LBUTTONDOWN and x < width else None)
    while not picked:
        cv2.imshow("calib_thermal", shown)
        key = cv2.waitKey(30) & 0xFF
        if key in (ord("q"), 27):
            return "quit"
        if key == ord(" "):
            return None
    return float(picked[0][0]), float(picked[0][1])


def pick(cands: list[dict], calib: Calib, click=click_point, log=print) -> list[list[float]]:
    """把每個候選點拿給 click(畫面, 說明, 相機幀的寬度) 問相機座標，組成 CSV 的列。沒有深度的候選點跳過。"""
    rows = []
    for i, c in enumerate(cands):
        if c["depth_mm"] is None:
            log(f"第 {i + 1} 個熱點沒有深度（ToF 中央沒有有效讀值），跳過。可以加 --depth-mm")
            continue
        got = click(preview(c), f"{i + 1}/{len(cands)}  thermal ({c['x']:.1f}, {c['y']:.1f})  +{c['rise']:.0f} C  {c['depth_mm']:.0f} mm",
                    c["image"].shape[1])
        if got == "quit":
            break
        if got is None:
            continue
        sx, sy = calib.camera.size[0] / c["image"].shape[1], calib.camera.size[1] / c["image"].shape[0]
        u, v = (got[0] + 0.5) * sx - 0.5, (got[1] + 0.5) * sy - 0.5            # 換成校正檔的影像大小
        rows.append([u, v, c["depth_mm"], c["x"], c["y"]])
        log(f"第 {i + 1} 個：相機 ({u:.0f}, {v:.0f})　熱像 ({c['x']:.2f}, {c['y']:.2f})　{c['depth_mm']:.0f} mm")
    return rows


# ---------------------------------------------------------------- 主程式
def report(points: np.ndarray, th: Thermal, res: np.ndarray, rms: float, before: float, mode: str) -> str:
    ax, ay, az = angles_deg(th.R)
    lines = [f"{len(points)} 點，--fit {mode}，模型 {th.model}",
             f"RMS 殘差：校正前 {before:.2f} 格 → 校正後 {rms:.2f} 格",
             f"角度：繞 x 軸 {ax:+.2f}°（上下傾）　繞 y 軸 {ay:+.2f}°（左右偏）　繞 z 軸 {az:+.2f}°（滾轉）",
             f"fx {th.fx:.3f}　fy {th.fy:.3f}　cx {th.cx:.2f}　cy {th.cy:.2f}" + ("" if mode == "all" else "（沒有動）"),
             "  #      u      v  深度mm  熱像 x      y   殘差 dx     dy   大小（格）"]
    for i, (p, r) in enumerate(zip(points, res)):
        d = float(np.hypot(*r))
        lines.append(f"{i + 1:3d} {p[0]:6.0f} {p[1]:6.0f} {p[2]:7.0f} {p[3]:7.2f} {p[4]:6.2f} {r[0]:+9.2f} {r[1]:+6.2f} {d:7.2f}" + ("  ←" if d > 0.5 else ""))
    if rms > 0.5:
        lines.append(f"注意：RMS {rms:.2f} 格超過 0.5 格。檢查標了箭頭的點有沒有點錯、深度對不對、三個感測器的方向有沒有確認過")
    if np.linalg.norm([ax, ay, az]) > 15:
        lines.append("注意：角度超過 15°，比較像是方向設定錯了（翻轉、鏡像），不是安裝歪斜")
    return "\n".join(lines)


def main(argv=None) -> int:
    a = argparse.ArgumentParser(description="熱像對相機的校正")
    a.add_argument("csv", nargs="?", type=Path, default=POINTS_PATH, help="對應點的 CSV（u,v,depth_mm,x,y）")
    a.add_argument("--from-dataset", type=Path, help="先從這個資料集用滑鼠點出對應點，加到 CSV 後面，再擬合")
    a.add_argument("--depth-mm", type=float, help="熱源的深度；不給就用 ToF 中央的讀值（熱源不在畫面中央時請自己量）")
    a.add_argument("--min-rise", type=float, default=3.0, help="熱點至少要比畫面中位數高幾度")
    a.add_argument("--fit", choices=("rotation", "all"), default="rotation")
    a.add_argument("--model", choices=("equidistant", "pinhole"), help="換投影模型（預設沿用校正檔裡的）")
    a.add_argument("--calib", type=Path, default=CALIB_PATH, help="校正檔")
    a.add_argument("--dry-run", action="store_true", help="只印結果，不寫校正檔")
    a = a.parse_args(argv)

    calib = load_calib(a.calib)
    if calib.camera.nominal:
        print("注意：相機內參還是預設值，先做 fusion.calib_camera 比較準")
    if a.from_dataset:
        cands = candidates(a.from_dataset, calib, a.depth_mm, a.min_rise)
        print(f"找到 {len(cands)} 個停住的熱點。右邊的小圖是熱像，十字是找到的熱點；在左邊的相機畫面裡點同一個熱源的中心。空白鍵跳過，q 結束")
        rows = pick(cands, calib)
        cv2.destroyAllWindows()
        if rows:
            append_points(a.csv, rows)
            print(f"{len(rows)} 點已加到 {a.csv}")
    if not a.csv.exists():
        print(f"找不到 {a.csv}")
        return 1
    points = read_points(a.csv)
    try:
        th, res, rms, before = fit(points, calib, a.fit, a.model)
    except ValueError as e:
        print(e)
        return 1
    print(report(points, th, res, rms, before, a.fit))
    if a.dry_run:
        print("--dry-run：沒有寫校正檔")
        return 0
    calib.thermal = th
    save_calib(calib, a.calib)
    print(f"已寫入 {a.calib} 的 thermal")
    return 0


if __name__ == "__main__":
    sys.exit(main())
