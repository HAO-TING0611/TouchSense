"""手套連線：WebSocket 81（控制）與 82（影像），協定見 ESP_AP_Guider/protocol/PROTOCOL.md。

這裡只扮演「手機」。只用 Python 標準函式庫。
"""
from __future__ import annotations

import base64
import os
import socket
import struct
import threading
import time
from dataclasses import dataclass

PROTO_VERSION = 1
STATUS, EVENT, VISION_RESULT, MODE_SET, HB_XIAO = 0x01, 0x05, 0x20, 0x23, 0x41
MAX_MESSAGE = 1 << 20


# ---------------------------------------------------------------- WebSocket 用戶端
class WebSocket:
    """二進位訊息的最小用戶端（RFC 6455）。一個執行緒讀；送出有鎖，可以從別的執行緒呼叫。"""

    def __init__(self, host: str, port: int, timeout: float):
        self.sock = socket.create_connection((host, port), timeout)   # 之後每次讀取也用這個逾時
        self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.buf = b""
        self.lock = threading.Lock()
        key = base64.b64encode(os.urandom(16)).decode()
        self.sock.sendall((f"GET / HTTP/1.1\r\nHost: {host}:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                           f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
        while b"\r\n\r\n" not in self.buf:
            self._fill()
            if len(self.buf) > 8192:
                raise ConnectionError("不是 WebSocket 伺服器")
        head, self.buf = self.buf.split(b"\r\n\r\n", 1)
        if b" 101 " not in head.split(b"\r\n", 1)[0]:
            raise ConnectionError("伺服器拒絕 WebSocket 連線")

    def _fill(self):
        data = self.sock.recv(65536)
        if not data:
            raise ConnectionError("對方關閉了連線")
        self.buf += data

    def _take(self, n: int) -> bytes:
        while len(self.buf) < n:
            self._fill()
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def recv(self) -> bytes:
        """下一則二進位訊息。文字訊息忽略。"""
        message, binary = b"", False
        while True:
            b0, b1 = self._take(2)
            n = b1 & 0x7F
            if n == 126:
                n = struct.unpack(">H", self._take(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", self._take(8))[0]
            if n + len(message) > MAX_MESSAGE:
                raise ConnectionError("訊息太長")
            data, op = self._take(n), b0 & 0x0F
            if op == 8:
                raise ConnectionError("對方關閉了連線")
            if op == 9:
                self._send(0x8A, data)
            elif op in (0, 1, 2):
                if op:
                    message, binary = b"", op == 2
                message += data
                if b0 & 0x80 and binary:
                    return message

    def send(self, data: bytes):
        self._send(0x82, data)

    def _send(self, b0: int, data: bytes):
        head = bytes([b0, 0x80 | len(data)]) if len(data) < 126 else struct.pack(">BBH", b0, 0x80 | 126, len(data))
        mask = os.urandom(4)
        body = bytes(c ^ mask[i & 3] for i, c in enumerate(data))
        with self.lock:
            self.sock.sendall(head + mask + body)

    def close(self):
        self.sock.close()


# ---------------------------------------------------------------- 訊息
@dataclass(frozen=True)
class Detection:
    hazard: int                              # 1 刀刃、2 尖端、3 碎片、4 剪刀
    conf: float
    box: tuple[float, float, float, float]   # 左、上、右、下，0–1


@dataclass
class Frame:
    frame_id: int
    capture_ms: int      # XIAO 的時鐘
    jpeg: bytes
    received: float      # time.monotonic()


def message(type_: int, seq: int, payload: bytes) -> bytes:
    return struct.pack("<BBH", type_, seq, len(payload)) + payload


def vision_result(frame_id: int, capture_ms: int, infer_ms: float, dets: list[Detection]) -> bytes:
    def byte(v: float) -> int:
        return min(255, max(0, round(v * 255)))

    out = struct.pack("<HHI", frame_id, min(65535, max(0, round(infer_ms))), capture_ms)
    top = sorted(dets, key=lambda d: -d.conf)[:3]
    out += bytes([len(top)])
    for d in top:
        x1, y1, x2, y2 = d.box
        out += bytes([d.hazard, byte(d.conf), byte((x1 + x2) / 2), byte((y1 + y2) / 2), byte(x2 - x1), byte(y2 - y1)])
    return out


# ---------------------------------------------------------------- 連線
class Glove:
    """兩條連線各用一個執行緒，斷線後每秒重連一次。"""

    def __init__(self, host: str, ports=(81, 82), log=print):
        self.host, self.ports, self.log = host, ports, log
        self.stopping = threading.Event()
        self.lock = threading.Condition()
        self.ctrl: WebSocket | None = None
        self.seq = 0
        self.versions: dict[int, int] = {}       # 哪一塊板子 → 協定版本
        self.status: bytes | None = None         # 最新的 STATUS payload
        self.status_at = 0.0
        self.xiao: bytes | None = None           # 最新的 0x41 payload
        self.clock: float | None = None          # monotonic(ms) − XIAO 的 millis()
        self.frame: Frame | None = None
        self.wanted_mode: tuple[int, int, float] | None = None   # 要的開關、剩幾次、下次重送時間
        for port, read in ((ports[0], self._read_ctrl), (ports[1], self._read_video)):
            threading.Thread(target=self._keep, args=(port, read), daemon=True).start()

    def _keep(self, port: int, read):
        told = None
        while not self.stopping.is_set():
            ws = None
            try:
                ws = WebSocket(self.host, port, 2.0)   # 2 秒沒收到東西就當作斷線（T6）
                self.log(f"{port} 已連線")
                told = None
                read(ws)
            except OSError as e:
                if str(e) != told and not self.stopping.is_set():
                    told = str(e)
                    self.log(f"{port} 連線中斷：{e}。每秒重試一次")
            finally:
                if ws:
                    ws.close()
                with self.lock:
                    if port == self.ports[0]:
                        self.ctrl = self.status = self.xiao = self.clock = None
                        self.versions.clear()
            self.stopping.wait(1.0)

    def _read_video(self, ws: WebSocket):
        while not self.stopping.is_set():
            m = ws.recv()
            if len(m) < 10:
                continue
            frame_id, capture = struct.unpack_from("<HI", m)
            with self.lock:
                self.frame = Frame(frame_id, capture, m[6:], time.monotonic())   # 只留最新一幀
                self.lock.notify_all()

    def _read_ctrl(self, ws: WebSocket):
        with self.lock:
            self.ctrl = ws
        while not self.stopping.is_set():
            m = ws.recv()
            if len(m) < 4 or struct.unpack_from("<H", m, 2)[0] != len(m) - 4:
                continue
            self._on_message(m[0], m[4:])
            self._retry_mode()

    def _on_message(self, type_: int, p: bytes):
        now = time.monotonic()
        with self.lock:
            if type_ in (STATUS, HB_XIAO) and p:
                if self.versions.get(type_) != p[0] and p[0] != PROTO_VERSION:
                    self.log(f"韌體的協定版本是 {p[0]}，這個程式是 {PROTO_VERSION}，不相容：停止送出辨識結果")
                self.versions[type_] = p[0]
                if p[0] != PROTO_VERSION:
                    return
            if type_ == STATUS and len(p) >= 28:
                self.status, self.status_at = p, now
            elif type_ == HB_XIAO and len(p) >= 18:
                self.xiao = p
                offset = now * 1000 - struct.unpack_from("<I", p, 4)[0]
                # 取最小值：傳輸時間只會讓差值變大。XIAO 重開機時連線會斷，這裡會重設
                self.clock = offset if self.clock is None else min(self.clock, offset)

    # ---- 給主程式用
    def next_frame(self, after: Frame | None, timeout: float) -> Frame | None:
        with self.lock:
            self.lock.wait_for(lambda: self.frame is not None and self.frame is not after, timeout)
            return self.frame if self.frame is not after else None

    def send(self, type_: int, payload: bytes) -> bool:
        with self.lock:
            ws = self.ctrl
            if ws is None or HB_XIAO not in self.versions or any(v != PROTO_VERSION for v in self.versions.values()):
                return False
            seq, self.seq = self.seq, (self.seq + 1) & 0xFF
        try:
            ws.send(message(type_, seq, payload))
            return True
        except OSError:
            return False                                 # 讀取的執行緒會重連

    def send_result(self, frame: Frame, dets: list[Detection]) -> bool:
        infer_ms = (time.monotonic() - frame.received) * 1000
        return self.send(VISION_RESULT, vision_result(frame.frame_id, frame.capture_ms, infer_ms, dets))

    def age_ms(self, frame: Frame) -> float | None:
        """從相機擷取到現在過了多久（誤差約為一次 Wi-Fi 傳輸時間）。"""
        with self.lock:
            return None if self.clock is None else time.monotonic() * 1000 - self.clock - frame.capture_ms

    @property
    def features(self) -> int | None:
        with self.lock:
            return self.status[2] if self.status and time.monotonic() - self.status_at < 1 else None

    def set_features(self, mask: int):
        """改三個開關。沒有專屬回覆，所以看 STATUS 有沒有變，最多送 3 次（第 10.3 節）。"""
        with self.lock:
            self.wanted_mode = (mask, 3, 0.0)
        self._retry_mode()

    def _retry_mode(self):
        with self.lock:
            if not self.wanted_mode:
                return
            mask, left, at = self.wanted_mode
            now = time.monotonic()
            if self.status and self.status[2] == mask:
                self.wanted_mode = None
                return
            if now < at:
                return
            if left == 0:
                self.wanted_mode = None
                self.log("手套沒有接受新的開關設定")
                return
            self.wanted_mode = (mask, left - 1, now + 0.5)
        self.send(MODE_SET, bytes([mask]))

    def close(self):
        self.stopping.set()
        with self.lock:
            if self.ctrl:
                self.ctrl.close()
