"""尖銳物辨識：YOLO-World 的英文名稱 → 協定的四種危險類別。"""
from __future__ import annotations

from pathlib import Path

import cv2
import numpy as np

from link import Detection

BLADE, POINT, SHARD, SCISSORS = 1, 2, 3, 4
HAZARD_NAME = {BLADE: "刀刃", POINT: "尖端", SHARD: "碎片", SCISSORS: "剪刀"}

# 名稱清單取自組員的 yoyo_sharp_obj/app.py（DEFAULT_SHARP_CLASSES、NOT_SHARP_CLASSES），
# 改了兩處：nail 會把指甲認成釘子，所以改成 metal nail，並把手指、指甲列為無害；自己訓練時加了 pliers、sword
HAZARD = {
    **dict.fromkeys(["knife", "kitchen knife", "utility knife", "box cutter", "scalpel", "razor blade", "razor", "saw",
                     "saw blade", "axe", "sword", "chisel", "wire cutter", "pliers", "cheese grater"], BLADE),
    **dict.fromkeys(["pen", "pen nib", "fountain pen", "pencil", "mechanical pencil", "drawing compass", "thumbtack",
                     "push pin", "staple", "staple remover", "needle", "sewing needle", "syringe", "safety pin", "metal nail",
                     "screw", "screwdriver", "awl", "ice pick", "skewer", "toothpick", "fork", "fish hook", "barbed wire",
                     "thorn"], POINT),
    **dict.fromkeys(["broken glass", "glass shard", "metal shard", "can lid"], SHARD),
    "scissors": SCISSORS,
    # 自己訓練的模型直接用這四個名稱（PROTOCOL.md 第 7.8 節）
    "blade": BLADE, "point": POINT, "shard": SHARD,
}
WORLD_CLASSES = [c for c in HAZARD if c not in ("blade", "point", "shard")]
# 不危險但長得像的東西：讓模型有更好的名稱可選，辨識到之後丟掉
DECOYS = ["spoon", "chopsticks", "person", "face", "hand", "cup", "cell phone", "remote control", "marker", "comb",
          "ruler", "eraser", "paper", "finger", "fingernail", "thumb"]

CONF_FLOOR = 0.25   # 協定規定的固定低門檻；警示用的門檻在手套（VISION_CONF_MIN）


# cv2.rotate 的代碼 → 把轉過的座標（0–1）換回原圖。None = 沒轉
TURNS = {None: lambda x, y: (x, y), 0: lambda x, y: (y, 1 - x), 1: lambda x, y: (1 - x, 1 - y), 2: lambda x, y: (1 - y, x)}


def box_back(turn: int | None, box: list[float]) -> tuple[float, float, float, float]:
    (ax, ay), (bx, by) = TURNS[turn](*box[:2]), TURNS[turn](*box[2:])
    return min(ax, bx), min(ay, by), max(ax, bx), max(ay, by)


def iou(a: tuple[float, ...], b: tuple[float, ...]) -> float:
    w, h = min(a[2], b[2]) - max(a[0], b[0]), min(a[3], b[3]) - max(a[1], b[1])
    if w <= 0 or h <= 0:
        return 0.0
    both = w * h
    return both / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - both)


def merge(found: list[tuple[float, str, tuple[float, float, float, float]]]) -> list[tuple[float, str, tuple[float, float, float, float]]]:
    """同一個東西在幾個方向都被認到時，只留信心值最高的名稱。無害的名稱也要一起比，才蓋得過誤認。"""
    kept = []
    for f in sorted(found, key=lambda f: -f[0]):
        if all(iou(f[2], k[2]) < 0.5 for k in kept):
            kept.append(f)
    return kept


class Detector:
    """手會轉，鏡頭裡的東西什麼方向都有，但模型只熟悉正的東西，所以四個方向各看一次。

    2026-12-21 用手套相機拍的 6 張照片：原圖 640 一張都沒認到；416 加四個方向，剪刀、鉗子、鑷子都認到（0.53–0.79）。
    樣本很少，換模型或拍了更多照片後要重新比較。
    """

    def __init__(self, weights: Path, imgsz: int = 416):
        from ultralytics import YOLO

        self.model, self.imgsz = YOLO(str(weights)), imgsz
        self.names = self.model.names
        if not any(n in HAZARD for n in self.names.values()):
            raise SystemExit(f"{weights} 的類別沒有任何尖銳物：{list(self.names.values())[:8]}…")

    def __call__(self, image: np.ndarray) -> list[Detection]:
        views = [image if t is None else cv2.rotate(image, t) for t in TURNS]
        results = self.model.predict(views, conf=CONF_FLOOR, imgsz=self.imgsz, verbose=False, agnostic_nms=True)
        found = [(float(p), self.names[int(c)], box_back(t, b)) for t, r in zip(TURNS, results)
                 for b, p, c in zip(r.boxes.xyxyn.tolist(), r.boxes.conf.tolist(), r.boxes.cls.tolist())]
        return [Detection(HAZARD[n], p, b) for p, n, b in merge(found) if n in HAZARD]


class ViewCheck:
    """畫面太暗或被蓋住時，「沒看到」不代表「沒有危險」，所以不回報，手套會告知辨識不可用。

    門檻是暫定值，要用手套相機實拍後再調。亮暗各一個門檻，避免在邊界一直切換。
    """

    def __init__(self):
        self.ok = True

    def __call__(self, image: np.ndarray) -> bool:
        gray = cv2.resize(cv2.cvtColor(image, cv2.COLOR_BGR2GRAY), (80, 60), interpolation=cv2.INTER_AREA)
        light, contrast = float(gray.mean()), float(gray.std())
        self.ok = (light > 28 and contrast > 10) if not self.ok else (light > 20 and contrast > 6)
        return self.ok


def prepare(out: Path):
    """下載 YOLOv8s-World 與 CLIP，把類別名稱寫進模型。只要做一次，之後不用網路也不用 CLIP。"""
    from ultralytics import YOLO
    from ultralytics.nn import text_model

    out.parent.mkdir(parents=True, exist_ok=True)
    text_model.WEIGHTS_DIR = out.parent              # CLIP 也放這裡，不放 C 槽
    model = YOLO(str(out.parent / "yolov8s-worldv2.pt"))
    model.set_classes(WORLD_CLASSES + DECOYS)
    model.save(str(out))
