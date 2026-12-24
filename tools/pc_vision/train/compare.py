"""比較幾個模型：compare.py 模型1.pt 模型2.pt …（和手套程式用同一套四個方向的辨識）

驗證圖（COCO val2017 做的，沒拿去訓練）：
  抓到   畫面裡的尖銳物有被框到（框對一半以上面積的 IoU ≥ 0.3）的比例
  誤報   畫面裡沒有尖銳物、卻框了東西的張數比例
兩個門檻：0.25 = 會送給手套，0.50 = 手套會警示。
手套實拍：D:/TouchSense/photos，檔名列在 photos.csv（檔名,1 有尖銳物／0 沒有）的才算。
"""
import csv
import random
import sys
from pathlib import Path

import cv2

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import detect  # noqa: E402
from make_dataset import NAMES, OUT, SHARP  # noqa: E402

PHOTOS = Path("D:/TouchSense/photos")


def validation(n=500):
    files = sorted((OUT / "images/val").glob("*.jpg"))
    random.Random(5).shuffle(files)
    for f in files[:n]:
        boxes = []
        for line in (OUT / "labels/val" / f"{f.stem}.txt").read_text().splitlines():
            c, x, y, w, h = line.split()
            x, y, w, h = map(float, (x, y, w, h))
            if NAMES[int(c)] in SHARP:
                boxes.append((x - w / 2, y - h / 2, x + w / 2, y + h / 2))
        yield f.stem[0], cv2.imread(str(f)), boxes


if __name__ == "__main__":
    val = list(validation())
    truth = {r[0]: r[1] == "1" for r in csv.reader(open(PHOTOS / "photos.csv", encoding="utf-8-sig")) if len(r) > 1} if (PHOTOS / "photos.csv").exists() else {}
    for path in sys.argv[1:]:
        d = detect.Detector(Path(path))
        found = [(k, d(i), b) for k, i, b in val]
        print(f"\n{path}")
        for t in (.25, .5):
            row = []
            for kind, title in (("c", "照片裁切"), ("p", "合成桌面")):
                hit = total = false = clean = 0
                for k, got, boxes in found:
                    if k != kind:
                        continue
                    got = [g.box for g in got if g.conf >= t]
                    total += len(boxes)
                    hit += sum(any(detect.iou(b, g) >= .3 for g in got) for b in boxes)
                    clean += not boxes
                    false += not boxes and bool(got)
                row.append(f"{title} 抓到 {hit}/{total}（{hit / max(1, total):.0%}）誤報 {false}/{clean}（{false / max(1, clean):.0%}）")
            print(f"  門檻 {t:.2f}  " + "；".join(row))
        for name, sharp in truth.items():
            got = sorted(d(cv2.imread(str(PHOTOS / name))), key=lambda g: -g.conf)
            best = f"{detect.HAZARD_NAME[got[0].hazard]} {got[0].conf:.2f}" if got else "沒框"
            print(f"  {name}  {'尖銳' if sharp else '無害'}  {best}")
