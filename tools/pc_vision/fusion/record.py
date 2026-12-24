"""把手套的相機、ToF、熱像連同收到的時間錄成一個資料集（格式見 dataset.py）。

    python -m fusion.record 192.168.4.1 --seconds 30 --name wall

存到 D:\\TouchSense\\fusion\\data\\<名稱，沒給就用時間>。按 Ctrl+C 或時間到就停。
"""
from __future__ import annotations

import argparse
import struct
import sys
import time
from pathlib import Path

from .dataset import DATA_DIR, Writer
from .live import LiveSource, now

KINDS = ("rgb", "tof", "thermal")
NAMES = {"rgb": "相機", "tof": "距離", "thermal": "熱像"}


def dropped_frames(frame_ids) -> int:
    """從 frame_id 的跳號算出沒收到的相機幀（第 5.5 節：XIAO 每取得一幀就加 1，65535 之後回到 0）。"""
    lost, last = 0, None
    for i in frame_ids:
        if last is not None and i is not None:
            d = (i - last) & 0xFFFF
            if 2 <= d < 0x8000:                            # 其餘當作 XIAO 重新開機，不算
                lost += d - 1
        last = i if i is not None else last
    return lost


def record(source: LiveSource, path: str | Path, seconds: float | None = None, log=print, notes: str = "") -> dict:
    """把 source 交出來的每一筆寫進 path，回傳統計。source 要用 decode=False、keep_all=True 建立。"""
    count = {k: 0 for k in KINDS}
    first, last, recent, ids = {}, {}, {k: 0 for k in KINDS}, []
    start = now()
    report = start + 1.0
    with Writer(path, "glove", notes) as w:
        try:
            while seconds is None or now() - start < seconds:
                ev = source.get(0.1)
                if ev is not None:
                    if ev.kind == "rgb":
                        w.add_rgb(ev.t, ev.meta["jpeg"], ev.meta["frame_id"], ev.meta["capture_ms"])
                        ids.append(ev.meta["frame_id"])
                    elif ev.kind == "tof":
                        w.add_tof(ev.t, ev.data)
                    else:
                        w.add_thermal(ev.t, ev.data)
                    count[ev.kind] += 1
                    recent[ev.kind] += 1
                    first.setdefault(ev.kind, ev.t)
                    last[ev.kind] = ev.t
                if now() >= report:
                    log(f"{report - start:4.0f} s　" + "　".join(f"{NAMES[k]} {recent[k]:2d}" for k in KINDS) + "　幀/秒")
                    recent = {k: 0 for k in KINDS}
                    report += 1.0
        except KeyboardInterrupt:
            log("停止")
        took = now() - start
        rate = {k: (count[k] - 1) / (last[k] - first[k]) if count[k] > 1 and last[k] > first[k] else 0.0 for k in KINDS}
        out = {"path": str(path), "seconds": round(took, 2), "counts": count, "rates": {k: round(v, 2) for k, v in rate.items()},
               "dropped_rgb": dropped_frames(ids), "queue_lost": source.lost}
        w.meta["record"] = {k: out[k] for k in ("seconds", "rates", "dropped_rgb", "queue_lost")}
    return out


def summary(out: dict) -> str:
    lines = [f"資料集：{out['path']}（{out['seconds']:.1f} 秒）"]
    for k in KINDS:
        lines.append(f"  {NAMES[k]}　{out['counts'][k]:5d} 筆　平均 {out['rates'][k]:5.2f} 幀/秒")
    lines.append(f"  相機掉幀（frame_id 跳號）：{out['dropped_rgb']}")
    if out["queue_lost"]:
        lines.append(f"  電腦來不及寫而丟掉：{out['queue_lost']} 筆")
    return "\n".join(lines)


def why_missing(count: dict, status: bytes | None) -> str:
    """有哪一路沒收到時，從最後一則 STATUS（第 8.1 節）找原因。"""
    out = []
    if not count["rgb"]:
        out.append("相機沒有影像（82 埠沒通，或相機故障）")
    if not count["tof"] or not count["thermal"]:
        if status is None:
            out.append("沒有收到 STATUS（81 埠沒通，或感測端沒有回應），所以距離和熱像要不到")
        else:
            errors = struct.unpack_from("<I", status, 12)[0]
            if not count["tof"] and errors & 1:
                out.append("手套回報測距感測器異常（ERR_TOF）")
            if not count["thermal"] and errors & 2:
                out.append("手套回報熱像感測器異常（ERR_THERMAL）")
            if status[11] & 3 != 3:
                out.append(f"手套沒有打開串流（stream_flags = 0x{status[11]:02X}）")
    return "；".join(out)


def main(argv=None) -> int:
    a = argparse.ArgumentParser(description="錄下手套的相機、ToF、熱像")
    a.add_argument("host", help="手套的位址；手套自己開熱點時是 192.168.4.1")
    a.add_argument("--seconds", type=float, help="錄幾秒；不給就錄到按 Ctrl+C")
    a.add_argument("--name", help="資料集名稱；不給就用現在的時間")
    a.add_argument("--out", type=Path, default=DATA_DIR / "data", help="資料集放哪個資料夾")
    a.add_argument("--notes", default="", help="備註，會寫進 meta.json")
    a = a.parse_args(argv)
    path = a.out / (a.name or time.strftime("%Y%m%d-%H%M%S"))
    if (path / "events.jsonl").exists():
        print(f"{path} 已經有資料集了，換一個名稱")
        return 2
    print(f"錄到 {path}，按 Ctrl+C 停止")
    with LiveSource(a.host, decode=False, keep_all=True) as src:
        out = record(src, path, a.seconds, notes=a.notes or f"host {a.host}")
        status = src.status
    print(summary(out))
    missing = [NAMES[k] for k in KINDS if not out["counts"][k]]
    if missing:
        print(f"沒有收到：{'、'.join(missing)}。{why_missing(out['counts'], status)}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
