"""看融合畫面：重播錄好的資料集、合成情境，或直接連手套。

用法（在 tools\\pc_vision 底下）：
  python -X utf8 -m fusion.view <資料集資料夾> [--calib calib.json] [--mode overlay|thermal|depth|rgb]
                                [--out out.mp4] [--png-dir 資料夾] [--no-window]
  python -X utf8 -m fusion.view --synth cup_300        直接播合成情境（名稱見 python -m fusion.synth --list）
  python -X utf8 -m fusion.view --live 192.168.4.1     連手套（需要 fusion.live）

校正檔：有給 --calib 就用它；合成資料用資料本身附的；否則用 D:\\TouchSense\\fusion\\calib.json，沒有這個檔就用 CAD 預設值。
視窗裡的按鍵：m 換模式、s 存一張 PNG、q 離開。
"""
from __future__ import annotations

import argparse
import sys
import time
from pathlib import Path

import cv2
import numpy as np

from . import dataset
from .calib import Calib
from .pipeline import MODES, Fusion, Result

WINDOW = "TouchSense fusion"


def pick_calib(explicit: str | None, attached: dict | None, log=print) -> Calib:
    """決定用哪一份校正。attached：合成資料集自己附的校正。"""
    default = dataset.DATA_DIR / "calib.json"
    if explicit:
        calib, where = Calib.load(explicit), explicit
    elif attached is not None:
        calib, where = Calib.from_dict(attached), "合成資料附的校正"
    elif default.exists():
        calib, where = Calib.load(default), str(default)
    else:
        calib, where = Calib.nominal(), "CAD 預設值"
    parts = [name for name, part in (("相機", calib.camera), ("ToF", calib.tof), ("熱像", calib.thermal)) if part.nominal]
    log(f"校正：{where}" + (f"（{'、'.join(parts)} 還是預設值，沒有用實物校正過）" if parts else ""))
    return calib


def hud(image: np.ndarray, mode: str, res: Result, ms: float) -> np.ndarray:
    """左上角一行狀態（OpenCV 畫不了中文，所以用英文）。"""
    def age(v):
        return "none" if v is None else f"{v * 1000:.0f} ms"

    text = f"{mode} | tof {age(res.age_s['tof'])} | thermal {age(res.age_s['thermal'])} | {ms:.0f} ms"
    if res.ambient_c is not None and np.isfinite(res.temp_c).any():
        text += f" | ambient {res.ambient_c:.1f} C | max {np.nanmax(res.temp_c):.1f} C"
    out = image.copy()
    out[:24] = out[:24] // 3                                 # 上緣壓暗當底，字才看得清楚
    cv2.putText(out, text, (8, 17), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (255, 255, 255), 1, cv2.LINE_AA)
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description="看融合畫面")
    ap.add_argument("dataset", nargs="?", help="資料集資料夾（fusion.record 或 fusion.synth 產生的）")
    ap.add_argument("--synth", metavar="情境", help="直接播合成情境")
    ap.add_argument("--live", metavar="主機", help="連手套（例如 192.168.4.1）")
    ap.add_argument("--calib", help="校正檔")
    ap.add_argument("--mode", choices=MODES, default="overlay")
    ap.add_argument("--out", help="存成影片（.mp4）")
    ap.add_argument("--fps", type=float, default=10.0, help="影片的幀率（預設 10）")
    ap.add_argument("--png-dir", help="每一幀存成 PNG 的資料夾")
    ap.add_argument("--no-window", action="store_true", help="不開視窗（只輸出檔案），用最快速度跑完")
    args = ap.parse_args()
    if sum(v is not None for v in (args.dataset, args.synth, args.live)) != 1:
        ap.error("請給一個來源：資料集資料夾、--synth 情境、--live 主機 三選一")

    # 來源
    attached, source, paced = None, None, not args.no_window
    if args.synth:
        from . import synth
        try:
            scn = synth.make(args.synth)
        except ValueError as e:
            print(e)
            return 2
        events, attached = iter(scn.events), scn.calib.to_dict()
    elif args.live:
        try:
            from .live import LiveSource                     # 另一個工具；沒有它時其餘功能照常
        except ImportError as e:
            print(f"沒辦法連線：找不到 fusion.live（{e}）")
            return 2
        source = LiveSource(args.live)
        events, paced = iter(source), False
    else:
        meta = dataset.read_meta(args.dataset)
        if meta.get("source") == "synth":
            attached = meta.get("calib")
        events = dataset.read(args.dataset)
    calib = pick_calib(args.calib, attached)

    png_dir = Path(args.png_dir) if args.png_dir else None
    if png_dir:
        png_dir.mkdir(parents=True, exist_ok=True)
    writer = None
    fusion: Fusion | None = None
    pending = []                                             # 第一張相機幀之前收到的 ToF、熱像
    mode, frames, total_ms, last_t, saved = args.mode, 0, 0.0, None, 0
    try:
        for ev in events:
            if ev.kind != "rgb":
                if fusion is not None:
                    fusion.push(ev)
                else:
                    pending.append(ev)
                continue
            if fusion is None:                               # 畫面大小以第一張相機幀為準
                fusion = Fusion(calib, (ev.data.shape[1], ev.data.shape[0]))
                for p in pending[-60:]:
                    fusion.push(p)
            t0 = time.perf_counter()
            res = fusion.render(ev.data, ev.t, mode)
            ms = (time.perf_counter() - t0) * 1000
            frames, total_ms = frames + 1, total_ms + ms
            shown = hud(res.image, mode, res, ms)
            if args.out:
                if writer is None:
                    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
                    writer = cv2.VideoWriter(args.out, cv2.VideoWriter_fourcc(*"mp4v"), args.fps, (shown.shape[1], shown.shape[0]))
                    if not writer.isOpened():
                        print(f"開不了影片檔：{args.out}")
                        return 2
                writer.write(shown)
            if png_dir:
                cv2.imwrite(str(png_dir / f"frame_{frames:06d}.png"), shown)
            if not args.no_window:
                cv2.imshow(WINDOW, shown)
                wait = 1
                if paced and last_t is not None:             # 重播時照原本的時間間隔
                    wait = max(1, int((ev.t - last_t) * 1000 - ms))
                key = cv2.waitKey(wait) & 0xFF
                if key == ord("q") or cv2.getWindowProperty(WINDOW, cv2.WND_PROP_VISIBLE) < 1:
                    break
                if key == ord("m"):
                    mode = MODES[(MODES.index(mode) + 1) % len(MODES)]
                if key == ord("s"):
                    folder = png_dir or dataset.DATA_DIR / "out"
                    folder.mkdir(parents=True, exist_ok=True)
                    saved += 1
                    name = folder / f"view_{time.strftime('%Y%m%d_%H%M%S')}_{saved}.png"
                    cv2.imwrite(str(name), shown)
                    print(f"存了 {name}")
            last_t = ev.t
    except KeyboardInterrupt:
        pass
    finally:
        if source is not None:
            source.close()
        if writer is not None:
            writer.release()
        if not args.no_window:
            cv2.destroyAllWindows()
    if frames == 0:
        print("沒有收到相機畫面")
        return 1
    print(f"共 {frames} 幀，每幀融合平均 {total_ms / frames:.1f} ms"
          + (f"；影片 {args.out}" if args.out else "") + (f"；PNG 在 {png_dir}" if png_dir else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
