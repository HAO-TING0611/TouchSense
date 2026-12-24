"""不需要手套的測試：用假手套（本機的兩個 WebSocket 伺服器）代替。執行 test.cmd。"""
import ast
import base64
import hashlib
import re
import socket
import struct
import threading
import time
import unittest
from pathlib import Path

import cv2
import numpy as np

import detect
from link import HB_XIAO, MODE_SET, STATUS, VISION_RESULT, Detection, Glove, message, vision_result

REPO = Path(__file__).resolve().parents[2]
VECTORS = REPO / "protocol" / "vectors"
TEAM_PROGRAM = REPO.parent / "yoyo_sharp_obj" / "app.py"          # 名稱清單的來源，不在這個 repo 裡


def vector(name):
    return (VECTORS / f"{name}.uart.bin").read_bytes()[6:-2]


class Port:
    """假手套的一個埠。新連線取代舊連線，和韌體一樣。"""

    def __init__(self):
        self.srv = socket.create_server(("127.0.0.1", 0))
        self.number = self.srv.getsockname()[1]
        self.conn, self.got, self.count = None, [], 0
        threading.Thread(target=self.accept, daemon=True).start()

    def accept(self):
        while True:
            try:
                c, _ = self.srv.accept()
            except OSError:
                return
            head = b""
            while b"\r\n\r\n" not in head:
                head += c.recv(4096)
            key = re.search(rb"Sec-WebSocket-Key: (\S+)", head)[1]
            ok = base64.b64encode(hashlib.sha1(key + b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest())
            c.sendall(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                      b"Sec-WebSocket-Accept: " + ok + b"\r\n\r\n")
            self.conn, self.count = c, self.count + 1
            threading.Thread(target=self.read, args=(c,), daemon=True).start()

    def read(self, c):
        f = c.makefile("rb")
        try:
            while len(h := f.read(2)) == 2:
                n = h[1] & 127
                if n == 126:
                    n = struct.unpack(">H", f.read(2))[0]
                assert h[1] & 128, "用戶端送出的訊息必須加遮罩"
                mask, data = f.read(4), f.read(n)
                self.got.append((h[0], bytes(b ^ mask[i % 4] for i, b in enumerate(data))))
        except OSError:
            pass

    def send(self, data, op=0x82):
        n = len(data)
        head = bytes([op, n]) if n < 126 else struct.pack(">BBH", op, 126, n) if n < 65536 else struct.pack(">BBQ", op, 127, n)
        try:
            self.conn.sendall(head + data)
        except (OSError, AttributeError):
            pass


class FakeGlove:
    def __init__(self, proto=1):
        self.ctrl, self.video = Port(), Port()
        self.proto, self.mode, self.deaf, self.beating, self.n, self.t0 = proto, 7, 0, True, 0, time.monotonic()
        self.jpeg = cv2.imencode(".jpg", np.random.default_rng(0).integers(0, 255, (480, 640, 3), np.uint8))[1].tobytes()
        threading.Thread(target=self.beat, daemon=True).start()

    def millis(self):
        return int((time.monotonic() - self.t0) * 1000)

    def beat(self):
        seen = 0
        while True:
            for _, m in self.ctrl.got[seen:]:
                if m[0] == MODE_SET:
                    if self.deaf:
                        self.deaf -= 1
                    else:
                        self.mode = m[4]
            seen = len(self.ctrl.got)
            if self.beating:
                hb = bytearray(vector("41_heartbeat_xiao"))
                hb[0] = self.proto
                struct.pack_into("<I", hb, 4, self.millis())
                st = bytearray(vector("01_status"))
                st[0], st[2] = self.proto, self.mode
                self.ctrl.send(message(HB_XIAO, self.n & 255, bytes(hb)))
                self.ctrl.send(message(STATUS, self.n & 255, bytes(st)))
                self.n += 1
            time.sleep(0.05)

    def frame(self, i):
        self.video.send(struct.pack("<HI", i, self.millis()) + self.jpeg)


def until(cond, seconds=5.0):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if cond():
            return True
        time.sleep(0.01)
    return False


class Messages(unittest.TestCase):
    def test_vision_result_matches_the_protocol_vectors(self):
        for name in ("20_vision_result", "20_vision_result_empty"):
            v = vector(name)
            frame_id, infer, capture, n = struct.unpack_from("<HHIB", v)
            dets = []
            for k in range(n):
                c, conf, cx, cy, w, h = (x / 255 for x in v[9 + 6 * k:15 + 6 * k])
                dets.append(Detection(round(c * 255), conf, (cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)))
            self.assertEqual(vision_result(frame_id, capture, infer, dets[::-1]), v)

    def test_only_the_three_most_confident_are_sent_and_values_are_clamped(self):
        dets = [Detection(1, c, (-0.1, 0, 1.2, 1)) for c in (0.3, 0.9, 0.5, 0.7)]
        v = vision_result(70000 & 0xFFFF, 5, 1e9, dets)
        self.assertEqual((len(v), v[8], v[10], v[16], v[22]), (27, 3, 230, 178, 128))
        self.assertEqual((v[2:4], v[13]), (b"\xff\xff", 255))


class Link(unittest.TestCase):
    def start(self, **kw):
        fake = FakeGlove(**kw)
        glove = Glove("127.0.0.1", (fake.ctrl.number, fake.video.number), log=lambda *_: None)
        self.addCleanup(glove.close)
        self.assertTrue(until(lambda: glove.versions and fake.video.conn))
        return fake, glove

    def test_results_come_back_for_the_newest_frame_only(self):
        fake, glove = self.start()
        for i in range(10):
            fake.frame(i)
        self.assertTrue(until(lambda: glove.frame and glove.frame.frame_id == 9))
        f = glove.next_frame(None, 1)
        self.assertEqual((f.frame_id, f.jpeg), (9, fake.jpeg))
        self.assertIsNone(glove.next_frame(f, 0.05))
        self.assertTrue(glove.send_result(f, [Detection(1, 0.8, (0.2, 0.2, 0.4, 0.4))]))
        self.assertTrue(until(lambda: fake.ctrl.got))
        op, m = fake.ctrl.got[0]
        self.assertEqual((op, m[0], len(m)), (0x82, VISION_RESULT, 4 + 15))
        self.assertEqual(struct.unpack_from("<H", m, 4)[0], 9)
        self.assertEqual(struct.unpack_from("<I", m, 8)[0], f.capture_ms)
        self.assertTrue(0 <= glove.age_ms(f) < 1000)

    def test_big_fragmented_and_ping_messages(self):
        fake, glove = self.start()
        fake.jpeg = b"\xff\xd8" + bytes(100_000) + b"\xff\xd9"
        fake.frame(1)
        self.assertTrue(until(lambda: glove.frame and len(glove.frame.jpeg) == 100_004))
        fake.video.send(struct.pack("<HI", 2, 0) + b"ab", op=0x02)
        fake.video.send(b"hi", op=0x89)
        fake.video.send(b"cdef", op=0x80)
        self.assertTrue(until(lambda: glove.frame.jpeg == b"abcdef"))
        self.assertTrue(until(lambda: (0x8A, b"hi") in fake.video.got))

    def test_switch_is_resent_until_the_glove_shows_it(self):
        fake, glove = self.start()
        self.assertTrue(until(lambda: glove.features == 7))
        fake.deaf = 2
        glove.set_features(6)
        self.assertTrue(until(lambda: glove.features == 6))
        self.assertEqual(len([1 for _, m in fake.ctrl.got if m[0] == MODE_SET]), 3)
        fake.deaf = 99
        glove.set_features(1)
        self.assertTrue(until(lambda: glove.wanted_mode is None))
        self.assertEqual(len([1 for _, m in fake.ctrl.got if m[0] == MODE_SET]), 6)

    def test_other_protocol_version_gets_nothing(self):
        fake, glove = self.start(proto=2)
        fake.frame(1)
        self.assertFalse(glove.send_result(glove.next_frame(None, 2), []))
        self.assertEqual(fake.ctrl.got, [])

    def test_reconnects_after_a_drop_and_after_silence(self):
        fake, glove = self.start()
        fake.ctrl.conn.shutdown(socket.SHUT_RDWR)
        self.assertTrue(until(lambda: fake.ctrl.count == 2 and glove.versions))
        fake.beating = False                             # 連線還在，但 2 秒沒有任何訊息
        self.assertTrue(until(lambda: fake.ctrl.count == 3, 6))
        fake.beating = True
        self.assertTrue(until(lambda: glove.send(VISION_RESULT, bytes(9))))


class Recognition(unittest.TestCase):
    @unittest.skipUnless(TEAM_PROGRAM.exists(), "旁邊沒有 yoyo_sharp_obj")
    def test_every_class_of_the_team_program_has_a_hazard(self):
        tree = ast.parse(TEAM_PROGRAM.read_text(encoding="utf-8"))
        lists = {t.id: ast.literal_eval(n.value) for n in tree.body if isinstance(n, ast.Assign) for t in n.targets
                 if isinstance(t, ast.Name) and t.id.endswith("SHARP_CLASSES") and isinstance(n.value, ast.List)}
        team = {"metal nail" if c == "nail" else c for c in lists["DEFAULT_SHARP_CLASSES"]}
        self.assertEqual(team | {"pliers", "sword"}, set(detect.WORLD_CLASSES))   # 這兩個是自己訓練時加的
        self.assertLessEqual(set(lists["NOT_SHARP_CLASSES"]), set(detect.DECOYS))

    def test_dark_or_covered_view_is_not_reported(self):
        scene = np.random.default_rng(1).integers(0, 255, (6, 8, 3), np.uint8).repeat(80, 0).repeat(80, 1)
        check = detect.ViewCheck()
        self.assertTrue(check(scene))
        self.assertFalse(check((scene * 0.05).astype(np.uint8)))
        self.assertFalse(check(np.full_like(scene, 130)))     # 鏡頭被東西貼住：亮但沒有內容
        self.assertTrue(check(scene))

    def test_boxes_from_turned_pictures_land_on_the_object(self):
        image = np.zeros((480, 640), np.uint8)
        image[48:96, 64:320] = 255                            # 左上角的橫條：0.1–0.5、0.1–0.2
        for turn in detect.TURNS:
            view = image if turn is None else cv2.rotate(image, turn)
            ys, xs = np.nonzero(view)
            h, w = view.shape
            box = detect.box_back(turn, [xs.min() / w, ys.min() / h, (xs.max() + 1) / w, (ys.max() + 1) / h])
            np.testing.assert_allclose(box, (0.1, 0.1, 0.5, 0.2), atol=1e-6, err_msg=f"方向 {turn}")

    def test_same_object_keeps_only_the_best_name(self):
        a, near, far = (0.1, 0.1, 0.5, 0.5), (0.12, 0.1, 0.5, 0.52), (0.6, 0.6, 0.9, 0.9)
        found = detect.merge([(0.4, "pen", a), (0.7, "finger", near), (0.5, "knife", far)])
        self.assertEqual([n for _, n, _ in found], ["finger", "knife"])   # 無害的名稱比較有把握時，不留誤認

    def test_prepared_model_keeps_its_classes(self):
        """沒有下載權重時也能測：用隨機權重與假的文字向量走一遍存檔、載入、推論。"""
        import tempfile

        import torch
        from ultralytics import YOLOWorld
        from ultralytics.nn.tasks import WorldModel

        real = WorldModel.get_text_pe
        WorldModel.get_text_pe = lambda self, text, **_: torch.nn.functional.normalize(torch.randn(1, len(text), 512), dim=-1)
        try:
            model = YOLOWorld("yolov8s-worldv2.yaml")
            model.set_classes(detect.WORLD_CLASSES + detect.DECOYS)
        finally:
            WorldModel.get_text_pe = real
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "m.pt"
            model.save(str(path))
            found = detect.Detector(path)
            self.assertEqual(sum(n in detect.HAZARD for n in found.names.values()), len(detect.WORLD_CLASSES))
            self.assertIsInstance(found(np.zeros((480, 640, 3), np.uint8)), list)


if __name__ == "__main__":
    unittest.main()
