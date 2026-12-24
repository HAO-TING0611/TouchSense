"""微調 YOLOv8s-World。用 D:/TouchSense/train/venv 的 Python 執行；結果在 D:/TouchSense/train/runs。

train.py [--epochs 40] [--name sharp1] [--resume]
train.py --data data_all --base runs/sharp1/weights/best.pt --name all1 --epochs 16 --lr 2e-4     從 sharp1 接著學日用品的名稱
"""
import argparse
import os
from pathlib import Path

ROOT, MODELS = Path("D:/TouchSense/train"), Path("D:/TouchSense/models")
os.environ["YOLO_CONFIG_DIR"] = str(ROOT / "cache")      # 設定與快取不放 C 槽
os.environ["OPENBLAS_NUM_THREADS"] = "1"                 # 省記憶體額度，用完時 GPU 會報 CUDA unknown error

from ultralytics import YOLOWorld  # noqa: E402
from ultralytics.engine import trainer  # noqa: E402
from ultralytics.nn import text_model  # noqa: E402

text_model.WEIGHTS_DIR = MODELS                          # 用已經下載的 CLIP
trainer.check_amp = lambda model: True                   # 原本的檢查會另外下載一個模型

if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default="data")
    ap.add_argument("--base", default=str(MODELS / "yolov8s-worldv2.pt"))
    ap.add_argument("--lr", type=float, default=3e-4)
    ap.add_argument("--epochs", type=int, default=40)
    ap.add_argument("--name", default="sharp1")
    ap.add_argument("--batch", type=int, default=16)
    ap.add_argument("--fraction", type=float, default=1.0)
    ap.add_argument("--workers", type=int, default=1)
    ap.add_argument("--resume", action="store_true")
    a = ap.parse_args()
    if a.resume:
        YOLOWorld(str(ROOT / "runs" / a.name / "weights/last.pt")).train(resume=True)
    else:
        YOLOWorld(str(ROOT / a.base)).train(
            data=str(ROOT / a.data / "data.yaml"), project=str(ROOT / "runs"), name=a.name, exist_ok=True,
            epochs=a.epochs, patience=12, imgsz=416, batch=a.batch, fraction=a.fraction, workers=a.workers, device=0, plots=False,
            optimizer="AdamW", lr0=a.lr, lrf=0.05, weight_decay=0.02, warmup_epochs=1, cos_lr=True,
            degrees=12, flipud=.5, fliplr=.5, scale=.4, translate=.1, mosaic=.4, close_mosaic=min(8, a.epochs // 3),
            hsv_h=.02, hsv_s=.6, hsv_v=.4, seed=1)
