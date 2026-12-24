"""電腦代替手機：收手套相機的影像、辨識尖銳物、把結果送回手套。

用法：run.cmd [手套位址]      例：run.cmd 192.168.4.1 或 run.cmd touchsense.local
按鍵：1 尖銳物、2 熱像、3 輔助抓取（開／關）；s 存一張原圖；q 離開
"""
from __future__ import annotations

import argparse
import statistics
import sys
import time
from collections import deque
from datetime import datetime
from pathlib import Path

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont

from detect import HAZARD_NAME, Detector, ViewCheck, prepare
from link import Glove

DATA = Path("D:/TouchSense")                         # C 槽快滿，模型與照片都放 D 槽
WORLD = DATA / "models" / "touchsense-world-s.pt"       # 現成模型，--prepare 會下載
TRAINED = DATA / "models" / "touchsense-all1.pt"        # 2026-12-23 自己訓練的，手機 App 用同一個；在 D 槽，不在 repo 裡
WEIGHTS = TRAINED if TRAINED.exists() else WORLD
FEATURES = (("尖銳物", 1), ("熱像", 2), ("輔助抓取", 4))
ALERT = {0x20: "危險警示", 0x30: "感測器異常", 0x11: "連線或辨識中斷", 0x12: "近物，相機沒確認", 0x01: "報距離", 0x02: "報溫度"}
FONT = ImageFont.truetype("C:/Windows/Fonts/msjh.ttc", 18)


def panel(image, dets, lines):
    h, w = image.shape[:2]
    pic = Image.new("RGB", (w, h + 26 * len(lines) + 8), (24, 24, 24))
    pic.paste(Image.fromarray(cv2.cvtColor(image, cv2.COLOR_BGR2RGB)))
    d = ImageDraw.Draw(pic)
    for x in dets:
        box = [x.box[0] * w, x.box[1] * h, x.box[2] * w, x.box[3] * h]
        d.rectangle(box, outline=(255, 70, 50), width=3)
        d.text((box[0] + 4, max(0, box[1] - 24)), f"{HAZARD_NAME[x.hazard]} {x.conf:.0%}", fill=(255, 90, 70), font=FONT,
               stroke_width=2, stroke_fill=(0, 0, 0))
    for i, text in enumerate(lines):
        d.text((8, h + 6 + 26 * i), text, fill=(235, 235, 235), font=FONT)
    return cv2.cvtColor(np.asarray(pic), cv2.COLOR_RGB2BGR)


def glove_text(glove: Glove) -> str:
    mask = glove.features
    if mask is None:
        return "手套：只連到 XIAO，沒收到 DevKit 的資料" if glove.xiao else "手套：未連線"
    s = glove.status
    on = "、".join(f"{i + 1} {n}{'開' if mask & bit else '關'}" for i, (n, bit) in enumerate(FEATURES))
    return f"手套：{on}；正在播：{ALERT.get(s[9], '—' if s[9] == 0 else f'樣式 {s[9]:#x}')}"


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("host", nargs="?", default="192.168.4.1")
    ap.add_argument("--weights", type=Path, default=WEIGHTS)
    ap.add_argument("--prepare", action="store_true", help="下載並準備模型（約 380 MB，只做一次）")
    ap.add_argument("--view", action="store_true", help="只看影像，不辨識、不回報")
    args = ap.parse_args()
    if args.prepare:
        prepare(WORLD)                       # 不可寫到 args.weights，會蓋掉自己訓練的模型
        print(f"模型已準備好：{WORLD}")
        return
    if not args.view and not args.weights.exists():
        raise SystemExit(f"找不到模型 {args.weights}。先執行 run.cmd --prepare（會下載約 380 MB），或加 --view 只看影像。")

    detector = None if args.view else Detector(args.weights)
    if detector:
        detector(np.zeros((480, 640, 3), np.uint8))   # 第一次推論特別慢，先跑掉
    visible, glove = ViewCheck(), Glove(args.host)
    frame, image, dets, times, ages = None, np.zeros((480, 640, 3), np.uint8), [], deque(maxlen=30), deque(maxlen=30)
    note, saved = "等待影像…", 0
    try:
        while True:
            new = glove.next_frame(frame, 0.2)
            if new:
                frame = new
                img = cv2.imdecode(np.frombuffer(frame.jpeg, np.uint8), cv2.IMREAD_COLOR)
                if img is None:
                    note = "收到壞掉的影像"
                    continue
                image, dets = img, []
                if not detector:
                    note = "只看影像"
                elif not visible(image):
                    note = "畫面太暗或被蓋住：停止回報，手套會告知辨識不可用"
                else:
                    dets = detector(image)
                    sent = glove.send_result(frame, dets)
                    note = "已回報" if sent else "還不能回報（控制連線沒接上或版本不符）"
                times.append(time.monotonic())
                if (age := glove.age_ms(frame)) is not None:
                    ages.append(age)
            elif frame and time.monotonic() - frame.received > 1:
                note, dets = "影像中斷", []
            fps = (len(times) - 1) / (times[-1] - times[0]) if len(times) > 1 and times[-1] > times[0] else 0
            lag = f"{statistics.median(ages):.0f} ms" if ages else "—"
            cv2.imshow("TouchSense", panel(image, dets, [f"{note}；{fps:.1f} 幀/秒；拍到至處理完 {lag}", glove_text(glove),
                                                    f"按 s 存照片（英文輸入法）；這次已存 {saved} 張"]))
            key = cv2.waitKey(1) & 0xFF
            if key == ord("q") or cv2.getWindowProperty("TouchSense", cv2.WND_PROP_VISIBLE) < 1:
                break
            if key in (ord("1"), ord("2"), ord("3")) and glove.features is not None:
                glove.set_features(glove.features ^ FEATURES[key - ord("1")][1])
            if key == ord("s") and frame:
                folder = DATA / "photos"
                folder.mkdir(parents=True, exist_ok=True)
                path = folder / f"{datetime.now():%Y%m%d_%H%M%S_%f}.jpg"
                path.write_bytes(frame.jpeg)
                saved += 1
                print(f"已存 {path}")
    finally:
        glove.close()
        cv2.destroyAllWindows()


if __name__ == "__main__":
    main()
