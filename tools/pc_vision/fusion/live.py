"""即時資料來源：連上手套的 WebSocket 81（控制）與 82（影像），把相機、ToF、熱像依收到的順序交出來。

    with LiveSource("192.168.4.1") as src:
        for ev in src:              # fusion.dataset.Event，直到 close()
            ...

依協定（PROTOCOL.md 第 7.7、10.2、10.3 節）要做的事都在這裡：
  每次連上都要重新送 STREAM_CTRL（感測端一斷線就把串流關掉），STATUS 沒顯示生效就每 0.5 秒重送；
  2 秒沒收到任何訊息就當作斷線；斷線後每秒重連，兩個埠各連各的。
手套每個埠一次只服務一個用戶端：這個程式連著的時候，App 和 main.py 會被擠掉。

時間 t 和 time.monotonic() 在同一條時間軸上，但用 perf_counter 取值：
Windows 上 Python 3.12 的 monotonic() 一格是 15.6 ms，拿來量延遲不夠細。
"""
from __future__ import annotations

import struct
import threading
import time
from collections import deque
from typing import Iterator

import cv2
import numpy as np

from link import HB_XIAO, PROTO_VERSION, STATUS, WebSocket, message

from .dataset import Event, thermal_from_c100

TOF_FRAME, THERMAL_FRAME, STREAM_CTRL = 0x02, 0x03, 0x25
STREAMS = 0x03        # STREAM_TOF | STREAM_THERMAL
SILENCE_S = 2.0       # 這麼久沒收到東西就當作斷線（T6）
RETRY_S = 1.0         # 斷線後多久重連（T5）
ASK_S = 0.5           # STREAM_CTRL 還沒生效時，多久重送一次
BACKLOG = 2000        # 沒人來拿的時候最多留幾筆（約一分鐘）

_EPOCH = time.monotonic() - time.perf_counter()


def now() -> float:
    """和 time.monotonic() 同一條時間軸（誤差在一格 15.6 ms 以內），解析度是 perf_counter 的。"""
    return time.perf_counter() + _EPOCH


class LiveSource:
    """可以直接用 for 走訪；也可以用 get(timeout) 一筆一筆拿，沒有資料時不會卡住。

    keep_all=False（預設，給即時顯示用）：新的相機幀到的時候，還沒被拿走的舊相機幀直接丟掉，
    處理比 10 幀/秒慢的時候畫面才不會越來越落後。錄製要每一幀都留，用 keep_all=True。
    """

    def __init__(self, host: str, decode: bool = True, ports=(81, 82), *, keep_all: bool = False, log=print):
        self.host, self.decode, self.ports, self.keep_all, self.log = host, decode, tuple(ports), keep_all, log
        self.status: bytes | None = None   # 最新的 STATUS payload（第 8.1 節）；控制連線斷掉時是 None
        self.skipped = 0                   # 來不及處理而丟掉的相機幀（keep_all=False 時）
        self.lost = 0                      # 佇列滿了丟掉的筆數
        self.bad = 0                       # 解不開的 JPEG
        self._stop = threading.Event()
        self._cv = threading.Condition()
        self._queue: deque = deque()
        self._ws: dict[int, WebSocket] = {}
        for port, session in ((self.ports[0], self._ctrl), (self.ports[1], self._video)):
            threading.Thread(target=self._keep, args=(port, session), daemon=True).start()

    # ---- 連線（各一個執行緒）
    def _keep(self, port: int, session):
        told = None                                        # 上一次說過的話；同一件事不重複說

        def say(text: str):
            nonlocal told
            if text != told and not self._stop.is_set():
                told = text
                self.log(text)

        while not self._stop.is_set():
            ws = None
            try:
                ws = WebSocket(self.host, port, SILENCE_S)
                self._ws[port] = ws
                session(ws, lambda: say(f"{port} 已連線"))
            except OSError as e:
                why = f"{SILENCE_S:.0f} 秒沒有收到資料" if isinstance(e, TimeoutError) else str(e)
                say(f"{port} {'連線中斷' if ws else '連不上'}：{why}。每秒重試一次")
            finally:
                self._ws.pop(port, None)
                if ws:
                    ws.close()
                if port == self.ports[0]:
                    self.status = None
            self._stop.wait(RETRY_S)

    def _video(self, ws: WebSocket, alive):
        while not self._stop.is_set():
            m = ws.recv()
            t = now()
            alive()
            if len(m) >= 10:                               # frame_id、capture_ms 之後才是 JPEG（第 5.5 節）
                frame_id, capture_ms = struct.unpack_from("<HI", m)
                self._put("rgb", t, m[6:], {"frame_id": frame_id, "capture_ms": capture_ms})

    def _ctrl(self, ws: WebSocket, alive):
        versions: dict[int, int] = {}                      # 哪一塊板子 → 協定版本
        seq, asked, tries = 0, 0.0, 0
        while not self._stop.is_set():
            m = ws.recv()
            t = now()
            alive()
            if len(m) < 4 or struct.unpack_from("<H", m, 2)[0] != len(m) - 4:
                continue                                   # 長度對不上的訊息要丟掉（第 5.4 節）
            kind, p = m[0], m[4:]
            if kind in (STATUS, HB_XIAO) and p:
                if p[0] != PROTO_VERSION and versions.get(kind) != p[0]:
                    self.log(f"韌體的協定版本是 {p[0]}，這個程式是 {PROTO_VERSION}，不相容：不收距離和熱像")
                versions[kind] = p[0]
            if any(v != PROTO_VERSION for v in versions.values()):
                continue
            if kind == STATUS and len(p) >= 28:
                self.status = p
                if p[11] & STREAMS == STREAMS:
                    tries = 0
                elif t - asked >= ASK_S:                   # 還沒開（剛連上、或指令掉了）：再要一次
                    ws.send(message(STREAM_CTRL, seq, bytes([STREAMS])))
                    seq, asked, tries = (seq + 1) & 0xFF, t, tries + 1
                    if tries == 4:                         # 協定說送 3 次沒生效要告訴使用者；這裡照 App 的做法繼續送
                        self.log("手套沒有打開距離和熱像串流（要求了 3 次都沒生效），繼續重送")
            elif kind == TOF_FRAME and len(p) == 128:
                self._put("tof", t, p, None)
            elif kind == THERMAL_FRAME and len(p) == 1536:
                self._put("thermal", t, p, None)

    # ---- 佇列
    def _put(self, kind: str, t: float, payload: bytes, meta: dict | None):
        with self._cv:
            if kind == "rgb" and not self.keep_all:
                n = len(self._queue)
                self._queue = deque(e for e in self._queue if e[0] != "rgb")
                self.skipped += n - len(self._queue)
            self._queue.append((kind, t, payload, meta))
            while len(self._queue) > BACKLOG:
                self._queue.popleft()
                self.lost += 1
            self._cv.notify()

    def _event(self, kind: str, t: float, payload: bytes, meta: dict | None) -> Event | None:
        if kind == "tof":
            return Event("tof", t, np.frombuffer(payload, "<u2").astype(np.uint16).reshape(8, 8))
        if kind == "thermal":
            return Event("thermal", t, thermal_from_c100(np.frombuffer(payload, "<i2")))
        raw = np.frombuffer(payload, np.uint8)
        image = cv2.imdecode(raw, cv2.IMREAD_COLOR) if self.decode else raw
        if image is None:
            self.bad += 1
            return None
        return Event("rgb", t, image, {**meta, "jpeg": payload})

    # ---- 給主程式用
    def get(self, timeout: float | None = None) -> Event | None:
        """下一筆。timeout 秒內沒有資料、或已經 close()，回傳 None。timeout=None 會等到有資料或 close()。"""
        end = None if timeout is None else time.monotonic() + timeout
        while True:
            with self._cv:
                while not self._queue and not self._stop.is_set():
                    left = 0.2 if end is None else min(0.2, end - time.monotonic())   # 分段等，Ctrl+C 才按得掉
                    if left <= 0:
                        return None
                    self._cv.wait(left)
                if self._stop.is_set():
                    return None
                item = self._queue.popleft()
            ev = self._event(*item)                        # JPEG 在拿的這一邊解，不佔用收資料的執行緒
            if ev is not None:
                return ev

    def __iter__(self) -> Iterator[Event]:
        while not self._stop.is_set():
            ev = self.get(0.2)
            if ev is not None:
                yield ev

    def close(self) -> None:
        self._stop.set()
        for ws in list(self._ws.values()):                 # 讓卡在讀取的執行緒馬上醒來
            ws.close()
        with self._cv:
            self._queue.clear()                            # close() 之後不再交出任何資料
            self._cv.notify_all()

    def __enter__(self) -> "LiveSource":
        return self

    def __exit__(self, *exc) -> None:
        self.close()
