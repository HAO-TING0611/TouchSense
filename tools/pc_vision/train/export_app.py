"""把訓練好的模型轉成 App 用的 ONNX：export_app.py [模型.pt]

輸出到 app/src/main/assets/sharp.onnx（約 50 MB）和 sharp_classes.txt。
sharp_classes.txt 一行一類，順序和模型輸出相同：協定的危險類別編號（0 = 無害）與名稱。
轉完會用 OpenCV 執行一次，確認和原模型的輸出一樣。
"""
import sys
from pathlib import Path

import cv2
import numpy as np
import torch
from torch.onnx._internal.torchscript_exporter import onnx_proto_utils
from ultralytics import YOLO

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import detect  # noqa: E402

SIZE = 416          # 和 detect.py 相同
ASSETS = Path(__file__).resolve().parents[3] / "app/src/main/assets"

if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    weights = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("D:/TouchSense/models/touchsense-all1.pt")
    yolo = YOLO(str(weights))
    net = yolo.model.float().fuse().eval()
    for m in net.modules():
        if hasattr(m, "export"):
            m.export, m.format = True, "onnx"       # 只留最後的框與分數，不留訓練用的中間輸出
    onnx_proto_utils._add_onnxscript_fn = lambda model, _: model   # 只有自訂函式才需要，這個模型沒有；省得多裝 onnx 套件
    x = torch.rand(1, 3, SIZE, SIZE)
    with torch.no_grad():
        want = net(x)
        want = (want[0] if isinstance(want, (tuple, list)) else want).numpy()
        ASSETS.mkdir(parents=True, exist_ok=True)
        out = ASSETS / "sharp.onnx"
        torch.onnx.export(net, x, str(out), input_names=["image"], output_names=["found"], opset_version=17, dynamo=False)
    (ASSETS / "sharp_classes.txt").write_text(
        "".join(f"{detect.HAZARD.get(n, 0)} {n}\n" for _, n in sorted(yolo.names.items())), encoding="utf-8", newline="\n")
    cv = cv2.dnn.readNetFromONNX(str(out))
    cv.setInput(x.numpy())
    got = cv.forward()
    print(f"{out}（{out.stat().st_size / 1e6:.1f} MB）輸出 {got.shape}，和原模型最大差 {np.abs(got - want).max():.5f}")
