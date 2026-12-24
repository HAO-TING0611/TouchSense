"""不需要手套的測試：錄製走假手套（tools/fake_glove，另開行程、用本機的臨時埠），校正工具用合成資料。

在 tools\\pc_vision 底下執行 python -X utf8 -m unittest -v fusion.test_io（fusion\\test.cmd 會連 test_core 一起跑）。只寫暫存資料夾，結束時刪掉。
"""
import contextlib
import importlib.util
import io
import math
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path

import cv2
import numpy as np

from . import calib_camera, calib_thermal, check_tof, dataset, measure_lag, record
from .calib import Calib
from .dataset import Event, Writer
from .live import LiveSource, now

FAKE = Path(__file__).resolve().parents[2] / "fake_glove" / "fake_glove.py"


def run(main, *args) -> tuple[int, str]:
    """執行某個工具的 main，回傳（結束碼, 印出來的字）。"""
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = main([str(a) for a in args])
    return code, out.getvalue()


class Temp(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.tmp = Path(d.name)


# ---------------------------------------------------------------- 假手套
def free_ports() -> tuple[int, int]:
    """找一組相鄰的空埠（假手套用 port 和 port + 1）和一個指令埠。"""
    for _ in range(50):
        a, b, c = socket.socket(), socket.socket(), socket.socket()
        try:
            a.bind(("127.0.0.1", 0))
            b.bind(("127.0.0.1", a.getsockname()[1] + 1))
            c.bind(("127.0.0.1", 0))
            return a.getsockname()[1], c.getsockname()[1]
        except OSError:
            continue
        finally:
            a.close(), b.close(), c.close()
    raise OSError("找不到相鄰的兩個空埠")


class Fake:
    def __init__(self, picture: Path):
        self.port, self.cmd = free_ports()
        self.proc = subprocess.Popen([sys.executable, "-X", "utf8", str(FAKE), "--port", str(self.port), "--cmd", str(self.cmd)],
                                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        end = time.monotonic() + 10
        while True:                                        # 指令埠最後才開，它通了就代表三個埠都好了
            try:
                self.command("show")
                break
            except OSError:
                if self.proc.poll() is not None or time.monotonic() > end:
                    self.stop()
                    raise OSError(f"假手套起不來（127.0.0.1 的 {self.port}、{self.port + 1} 綁不住？）")
                time.sleep(0.1)
        self.command(f"img {picture}")

    @property
    def ports(self):
        return self.port, self.port + 1

    def command(self, line: str) -> str:
        with socket.create_connection(("127.0.0.1", self.cmd), 2) as s:
            s.sendall(line.encode())
            return s.recv(4096).decode()

    def stop(self):
        self.proc.terminate()                              # 只停自己開的這一個行程
        self.proc.wait(5)


class Live(Temp):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.dir.cleanup)
        y, x = np.mgrid[0:120, 0:160]
        scene = np.dstack([x, y, x + y]).astype(np.uint8)
        cls.jpeg = cv2.imencode(".jpg", scene)[1].tobytes()
        picture = Path(cls.dir.name) / "scene.jpg"
        picture.write_bytes(cls.jpeg)
        try:
            cls.fake = Fake(picture)
        except OSError as e:
            raise unittest.SkipTest(str(e))
        cls.addClassCleanup(cls.fake.stop)

    def source(self, **kw):
        src = LiveSource("127.0.0.1", ports=self.fake.ports, log=lambda *_: None, **kw)
        self.addCleanup(src.close)
        return src

    def test_record_and_read_back(self):
        path = self.tmp / "rec"
        out = record.record(self.source(decode=False, keep_all=True), path, seconds=3.0, log=lambda *_: None)
        self.assertGreaterEqual(out["counts"]["rgb"], 24)             # 假手套：相機 10 幀/秒，距離和熱像各 5 幀/秒
        self.assertGreaterEqual(out["counts"]["tof"], 10)
        self.assertGreaterEqual(out["counts"]["thermal"], 10)
        self.assertAlmostEqual(out["rates"]["rgb"], 10, delta=1.5)
        self.assertAlmostEqual(out["rates"]["tof"], 5, delta=1.0)
        self.assertAlmostEqual(out["rates"]["thermal"], 5, delta=1.0)
        self.assertEqual(out["dropped_rgb"], 0)

        meta = dataset.read_meta(path)
        self.assertEqual((meta["source"], meta["counts"]), ("glove", out["counts"]))
        events = list(dataset.read(path))
        self.assertEqual({k: sum(e.kind == k for e in events) for k in out["counts"]}, out["counts"])
        times = [e.t for e in events]
        self.assertEqual(times, sorted(times))
        rgb = [e for e in events if e.kind == "rgb"]
        self.assertEqual(rgb[0].data.shape, (120, 160, 3))
        self.assertEqual((path / rgb[0].meta["file"]).read_bytes(), self.jpeg)          # JPEG 原檔，沒有重新壓縮
        ids = [e.meta["frame_id"] for e in rgb]
        self.assertEqual(ids, list(range(ids[0], ids[0] + len(ids))))
        self.assertGreater(rgb[-1].meta["capture_ms"], rgb[0].meta["capture_ms"])
        tof = next(e for e in events if e.kind == "tof").data
        self.assertEqual((tof.shape, tof.dtype), ((8, 8), np.uint16))
        self.assertEqual((int((tof[3] == 230).sum()), int(tof[0, 0])), (2, 1500))       # 假手套：2 區寬的物體，後面是牆
        heat = next(e for e in events if e.kind == "thermal").data
        self.assertEqual((heat.shape, heat.dtype), ((24, 32), np.float32))
        self.assertAlmostEqual(float(heat[11, 7]), 31.0, places=2)                      # 假手套：熱物在左邊
        self.assertAlmostEqual(float(heat[0, 27]), 25.0, places=2)
        self.assertTrue(np.isnan(heat[:, :4]).all() and np.isnan(heat[:, 28:]).all())   # 和真手套一樣，左右各 4 欄沒有資料

    def test_decoded_events_reconnect_and_close(self):
        src = self.source()
        seen, end = {}, time.monotonic() + 8
        while len(seen) < 3 and time.monotonic() < end:
            ev = src.get(0.5)
            if ev is not None:
                seen.setdefault(ev.kind, ev)
        self.assertEqual(set(seen), {"rgb", "tof", "thermal"})
        self.assertEqual((seen["rgb"].data.shape, seen["rgb"].meta["jpeg"]), ((120, 160, 3), self.jpeg))
        self.assertEqual({"frame_id", "capture_ms", "jpeg"}, set(seen["rgb"].meta))
        self.assertEqual((seen["tof"].data.shape, seen["tof"].data.dtype), ((8, 8), np.uint16))
        self.assertEqual((seen["thermal"].data.shape, seen["thermal"].data.dtype), ((24, 32), np.float32))
        self.assertEqual(int(seen["tof"].data[3].min()), 230)
        self.assertAlmostEqual(float(seen["thermal"].data[11, 7]), 31.0, places=2)
        raw = np.full(768, 2500, "<i2")
        raw[5] = -32768                                     # 無效的格子要變成 NaN
        heat = src._event("thermal", 0.0, raw.tobytes(), None).data
        self.assertTrue(np.isnan(heat[0, 5]) and heat[0, 4] == 25.0)
        self.assertLess(abs(seen["rgb"].t - time.monotonic()), 5)                       # 和 monotonic() 同一條時間軸
        self.assertEqual(src.status[11] & 3, 3)

        self.fake.command("drop")                           # 控制連線被切斷：要自己重連，而且重新要求串流
        cut, again = now(), None
        end = time.monotonic() + 10
        while again is None and time.monotonic() < end:
            ev = src.get(0.5)
            if ev is not None and ev.kind == "tof" and ev.t > cut + 0.5:
                again = ev
        self.assertIsNotNone(again, "斷線後沒有再收到 ToF")

        threading.Timer(0.5, src.close).start()
        t0 = time.monotonic()
        for _ in src:                                       # close() 之後 for 要結束
            pass
        self.assertLess(time.monotonic() - t0, 3)
        self.assertIsNone(src.get(0.1))

    def test_silence_is_treated_as_a_dropped_link(self):
        said = []
        src = LiveSource("127.0.0.1", decode=False, ports=self.fake.ports, log=said.append)
        self.addCleanup(src.close)
        self.addCleanup(self.fake.command, "silent 0")
        end = time.monotonic() + 8
        while src.status is None and time.monotonic() < end:
            src.get(0.2)
        self.assertIsNotNone(src.status)
        self.fake.command("silent 1")                       # 連線還在，但控制埠不再送任何東西
        end = time.monotonic() + 6
        while not any("2 秒沒有收到資料" in line for line in said) and time.monotonic() < end:
            src.get(0.2)
        self.assertTrue(any(line.startswith(f"{self.fake.port} 連線中斷：2 秒沒有收到資料") for line in said), said)
        self.assertIsNone(src.status)
        self.fake.command("silent 0")
        cut, again = now(), None
        end = time.monotonic() + 8
        while again is None and time.monotonic() < end:
            ev = src.get(0.5)
            if ev is not None and ev.kind == "thermal" and ev.t > cut:
                again = ev
        self.assertIsNotNone(again, "恢復之後沒有再收到熱像")

    def test_slow_reader_gets_only_the_newest_camera_frame(self):
        src = self.source(decode=False)
        time.sleep(2.5)                                     # 這段時間沒有人來拿
        kinds = []
        while (ev := src.get(0)) is not None:
            kinds.append(ev.kind)
        self.assertLessEqual(kinds.count("rgb"), 2)         # 留下最新的一幀；拿的時候可能剛好又來一幀
        self.assertGreaterEqual(kinds.count("tof"), 5)
        self.assertGreater(src.skipped, 10)

    def test_nothing_listening_does_not_block(self):
        a = socket.socket()
        a.bind(("127.0.0.1", 0))
        port = a.getsockname()[1]
        a.close()
        src = LiveSource("127.0.0.1", ports=(port, port), log=lambda *_: None)
        self.addCleanup(src.close)
        t0 = time.monotonic()
        self.assertIsNone(src.get(0.3))
        self.assertLess(time.monotonic() - t0, 1.0)


class FakeRules(unittest.TestCase):
    """假手套的規則要和韌體一樣，不然在模擬器裡試到的是手套不會做的事。每個測試載入一份新的，不連線。"""

    def setUp(self):
        spec = importlib.util.spec_from_file_location("fake_glove", FAKE)
        self.fake = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.fake)

    def alerts(self, *lines: str) -> set:
        """輸入指令之後進行中的警示：1 = 尖銳物，2 = 高溫預警，3 = 高溫強預警，4 = 低溫。"""
        for line in lines:
            self.assertEqual(self.fake.command(line), "好", line)
        self.fake.update_alerts(0)
        return set(self.fake.alerts)

    def test_values_that_do_not_fit_are_refused(self):
        for line in ("hot 330", "cold -400", "bat 300", "bat -1", "dist 70000", "dir 3", "rssi -200", "stage 5", "mode 8", "err -1", "hot x"):
            before = dict(self.fake.glove)
            self.assertTrue(self.fake.command(line).startswith("數值不對"), line)
            self.assertEqual(self.fake.glove, before, line)
        self.assertEqual(self.fake.command("err 0x800"), "好")                # 相機、版本的錯誤旗標在第 8 位元以上
        for name in ("hot", "cold", "dist", "dir", "side"):                   # 範圍的兩端都要裝得進封包
            for v in self.fake.LIMITS[name]:
                self.fake.command(f"{name} {v}")
                self.assertEqual((len(self.fake.thermal()), len(self.fake.distance())), (1536, 128))

    def test_temperature_alerts_end_at_the_limit_minus_hysteresis(self):
        self.assertEqual([self.alerts(f"hot {t}") for t in (49, 50, 48, 47, 48)], [set(), {2}, {2}, set(), set()])
        self.assertEqual([self.alerts(f"hot {t}") for t in (60, 58, 57, 47)], [{3}, {3}, {2}, set()])
        self.assertEqual([self.alerts(f"cold {t}") for t in (6, 5, 7, 8, 7)], [set(), {4}, {4}, set(), set()])
        self.assertEqual([self.alerts("hot 70", f"life {n}") for n in (6, 0, 3)], [set(), set(), {3}])
        self.fake.params[4] = 0                                               # 沒有遲滯時，剛好在門檻上不能一直開關
        self.assertEqual([self.alerts("hot 50") for _ in range(3)], [{2}] * 3)

    def test_sharp_alert_needs_a_near_thing_and_a_normal_state(self):
        self.fake.results.update(at=time.monotonic() + 60, votes=[1, 1, 1])   # 這段時間辨識結果都算新的
        self.assertEqual([self.alerts(f"dist {mm}") for mm in (151, 150, 169, 170, 160, 0)], [set(), {1}, {1}, set(), set(), set()])
        self.assertEqual(self.alerts("dist 100"), {1})
        for state, normal in (("life 6", "life 3"), ("life 0", "life 3"), ("stage 1", "stage 0"), ("err 1", "err 0")):
            self.assertEqual((self.alerts(state), self.alerts(normal)), (set(), {1}), state)
        self.fake.results["votes"] = [4, 0, 1]                                # 辨識改變主意：說最後看到的那一種，不是編號最大的
        self.alerts("life 6")
        self.fake.command("life 3")
        (event,) = self.fake.update_alerts(0)
        self.assertEqual(event[4:7], bytes([1, 1, 1]))                        # 警示觸發、尖銳物、刀刃

    def test_typed_pattern_wins_until_it_is_set_to_zero(self):
        self.alerts()
        self.assertEqual(self.fake.pattern(), 1)                              # 230 mm 處有東西：距離回饋
        self.alerts("pattern 0x12")
        self.assertEqual(self.fake.pattern(), 0x12)
        self.alerts("pattern 0", "hot 70")
        self.assertEqual(self.fake.pattern(), 32)
        self.alerts("hot 25")
        for state, normal in (("err 1", "err 0"), ("life 6", "life 3"), ("life 0", "life 3")):   # 測距壞了、測試、開機中：不報距離
            self.alerts(state)
            self.assertEqual(self.fake.pattern(), 0, state)
            self.alerts(normal)
            self.assertEqual(self.fake.pattern(), 1, normal)

    def test_settings_are_clamped_and_refused_like_in_the_firmware(self):
        for i, v, result, stored in ((5, 200, 0, 200), (5, 5, 1, 50), (9, 0, 1, 64), (8, 0x3F, 1, 0x3A), (8, 0x05, 4, 0x3A), (8, 0x40, 4, 0x3A),
                                     (1, 6000, 4, 5000), (2, 5000, 4, 6000), (1, 100, 1, 2500), (2, 99999, 1, 15000)):
            self.assertEqual((self.fake.set_param(i, v), self.fake.params[i]), (result, stored), (i, v))
        self.assertEqual(self.fake.set_param(99, 1), 2)
        ask = bytes([0x22, 0, 1, 0, 99])
        self.assertEqual(self.fake.answer(ask, None), [(6, bytes([99, 2, 0, 0, 0, 0, 0, 0]))])

    def test_test_mode_is_a_setting_that_changes_the_state(self):
        def replies(kind: int, payload: bytes) -> list[tuple[int, int, int]]:
            with contextlib.redirect_stdout(io.StringIO()):
                out = self.fake.answer(struct.pack("<BBH", kind, 0, len(payload)) + payload, None)
            return [struct.unpack("<BBxxi", p) for _, p in out]                # （編號、結果、值）

        for life, stage, v, result, after in ((3, 0, 1, 0, 6), (6, 0, 1, 0, 6), (6, 0, 0, 0, 3), (4, 0, 0, 0, 4), (2, 0, 5, 1, 6),
                                              (0, 0, 1, 4, 0), (5, 0, 1, 4, 5), (3, 1, 1, 4, 3)):
            self.fake.glove.update(life=life, stage=stage)
            self.assertEqual(replies(0x21, struct.pack("<Bxxxi", 0x40, v)), [(0x40, result, int(after == 6))], (life, stage, v))
            self.assertEqual(self.fake.glove["life"], after, (life, stage, v))
            self.assertEqual(replies(0x22, b"\x40"), [(0x40, 0, int(after == 6))])
        self.assertEqual([i for i, _, _ in replies(0x22, b"\xff")], [*range(1, 11), 0x40])

    def test_power_off_cuts_the_app_at_once(self):
        self.fake.phone, app = socket.socketpair()
        self.addCleanup(self.fake.phone.close)
        self.addCleanup(app.close)
        app.settimeout(1)
        self.fake.command("down 1")
        self.fake.command("down 0")                                           # 沒有等 beat 的下一輪
        self.assertEqual(app.recv(1), b"")

    def test_wifi_goes_off_on_a_low_battery_and_comes_back(self):
        seen = []
        for t, line in ((10, "stage 0"), (11.9, "stage 1"), (12.1, "stage 1"), (13, "stage 1"), (17.9, "stage 0"), (18.1, "stage 0")):
            self.fake.command(line)
            self.fake.save_power(t)
            seen.append(bool(self.fake.off()))
        self.assertEqual(seen, [False, False, True, True, True, False])
        self.fake.command("sensor 0")                                         # 感測端沒有回應時不知道電量
        self.fake.command("stage 2")
        self.fake.save_power(20)
        self.fake.save_power(60)
        self.assertFalse(self.fake.off())


class Stub:
    """不連線的資料來源：交完手上的幾筆之後，像使用者按了 Ctrl+C。"""
    lost = 0

    def __init__(self, events):
        self.events = list(events)

    def get(self, timeout=None):
        if not self.events:
            raise KeyboardInterrupt
        return self.events.pop(0)


class Recording(Temp):
    def test_ctrl_c_stops_cleanly_and_the_dataset_is_complete(self):
        jpeg = cv2.imencode(".jpg", np.full((48, 64, 3), 90, np.uint8))[1].tobytes()
        heat = np.full((24, 32), 21.5, np.float32)
        heat[2, 3] = np.nan
        events = [Event("rgb", 1.00, np.frombuffer(jpeg, np.uint8), {"frame_id": 7, "capture_ms": 100, "jpeg": jpeg}),
                  Event("tof", 1.02, np.arange(64, dtype=np.uint16).reshape(8, 8)),
                  Event("thermal", 1.05, heat),
                  Event("rgb", 1.20, np.frombuffer(jpeg, np.uint8), {"frame_id": 9, "capture_ms": 300, "jpeg": jpeg})]
        said = []
        out = record.record(Stub(events), self.tmp / "rec", log=said.append)
        self.assertIn("停止", said)
        self.assertEqual((out["counts"], out["dropped_rgb"]), ({"rgb": 2, "tof": 1, "thermal": 1}, 1))   # frame_id 7 → 9：掉一幀
        self.assertAlmostEqual(out["rates"]["rgb"], 5.0, places=1)
        self.assertIn("相機掉幀（frame_id 跳號）：1", record.summary(out))
        back = list(dataset.read(self.tmp / "rec", decode=False))
        self.assertEqual([(e.kind, e.t) for e in back], [("rgb", 1.0), ("tof", 1.02), ("thermal", 1.05), ("rgb", 1.2)])
        self.assertEqual(back[0].data.tobytes(), jpeg)
        self.assertEqual((back[3].meta["frame_id"], back[3].meta["capture_ms"]), (9, 300))
        np.testing.assert_array_equal(back[1].data, events[1].data)
        np.testing.assert_array_equal(back[2].data, heat)                    # NaN 也要原樣回來
        self.assertEqual(dataset.read_meta(self.tmp / "rec")["record"]["dropped_rgb"], 1)

    def test_missing_streams_are_explained_from_the_status(self):
        status = bytearray(28)
        status[11] = 3
        self.assertEqual(record.why_missing({"rgb": 5, "tof": 5, "thermal": 5}, bytes(status)), "")
        self.assertIn("沒有收到 STATUS", record.why_missing({"rgb": 5, "tof": 0, "thermal": 0}, None))
        status[12] = 1
        self.assertIn("ERR_TOF", record.why_missing({"rgb": 5, "tof": 0, "thermal": 5}, bytes(status)))
        status[11], status[12] = 0, 0
        self.assertIn("stream_flags = 0x00", record.why_missing({"rgb": 5, "tof": 0, "thermal": 0}, bytes(status)))
        self.assertIn("相機沒有影像", record.why_missing({"rgb": 0, "tof": 5, "thermal": 5}, bytes(status)))

    def test_dropped_frames_are_counted_from_frame_id_gaps(self):
        self.assertEqual(record.dropped_frames([1, 2, 5, 6, 65535, 0, 3]), 4)    # 2→5 掉 2、0→3 掉 2；6→65535 當作重開機
        self.assertEqual(record.dropped_frames([]), 0)


# ---------------------------------------------------------------- 相機
def board_texture(cols: int, rows: int, ppm: int, square: float) -> np.ndarray:
    """棋盤的正面圖：(cols + 1) × (rows + 1) 格，四周留一格白邊。"""
    s = int(square * ppm)
    tex = np.full(((rows + 3) * s, (cols + 3) * s), 255, np.uint8)
    for j in range(rows + 1):
        for i in range(cols + 1):
            if (i + j) % 2 == 0:
                tex[(j + 1) * s:(j + 2) * s, (i + 1) * s:(i + 2) * s] = 0
    return cv2.GaussianBlur(tex, (0, 0), 1.0)


def render_board(tex, K, rvec, tvec, ppm: int, square: float, size=(640, 480)) -> np.ndarray:
    """把棋盤照姿勢畫進相機畫面。板子座標的原點在第一個內角點；貼圖索引 x 對到板子的 (x + 0.5) / ppm − 2 格。"""
    R = cv2.Rodrigues(np.asarray(rvec, float))[0]
    A = np.array([[1 / ppm, 0, 0.5 / ppm - 2 * square], [0, 1 / ppm, 0.5 / ppm - 2 * square], [0, 0, 1]])
    H = K @ np.column_stack([R[:, 0], R[:, 1], tvec]) @ A
    return cv2.warpPerspective(tex, H, size, flags=cv2.INTER_LINEAR, borderValue=128)


def board_views(K, n: int, cols=9, rows=6, square=25.0, seed=1) -> list[np.ndarray]:
    rng = np.random.default_rng(seed)
    tex, out = board_texture(cols, rows, 2, square), []
    while len(out) < n:
        rvec = rng.uniform(-0.5, 0.5, 3) * [1, 1, 0.3]
        z = rng.uniform(350, 800)
        center = np.array([rng.uniform(-0.3, 0.3) * z, rng.uniform(-0.2, 0.2) * z, z])
        tvec = center - cv2.Rodrigues(rvec)[0] @ np.array([cols * square / 2, rows * square / 2, 0])
        image = render_board(tex, K, rvec, tvec, 2, square)
        if calib_camera.find_corners(image, (cols, rows)) is not None:
            out.append(image)
    return out


class CameraCalibration(Temp):
    K = np.array([[610.0, 0, 330.0], [0, 605.0, 250.0], [0, 0, 1]])

    def test_folder_of_chessboard_pictures_recovers_the_intrinsics(self):
        folder = self.tmp / "chess"
        folder.mkdir()
        for i, image in enumerate(board_views(self.K, 14)):
            (folder / f"{i:02d}.png").write_bytes(cv2.imencode(".png", image)[1].tobytes())
        path = self.tmp / "calib.json"
        code, text = run(calib_camera.main, folder, "--cols", 9, "--rows", 6, "--square-mm", 25, "--calib", path)
        self.assertEqual(code, 0, text)
        self.assertNotIn("注意", text)
        cal = Calib.load(path)
        cam = cal.camera
        self.assertFalse(cam.nominal)
        self.assertTrue(cal.thermal.nominal and cal.tof.nominal)            # 其他段落不動
        self.assertEqual(cam.size, (640, 480))
        self.assertLess(abs(cam.fx / 610 - 1), 0.01)
        self.assertLess(abs(cam.fy / 605 - 1), 0.01)
        self.assertLess(max(abs(cam.cx - 330), abs(cam.cy - 250)), 2.0)     # 座標值 = 像素索引
        self.assertLess(max(abs(d) for d in cam.dist), 0.02)
        h, v = calib_camera.fov_deg(cam)
        self.assertAlmostEqual(h, 2 * math.degrees(math.atan(320 / 610)), delta=0.5)
        self.assertIn("水平視角", text)

        # 再跑一次：camera 被更新，舊檔留成 .bak
        code, _ = run(calib_camera.main, folder, "--calib", path)
        self.assertEqual(code, 0)
        self.assertTrue(path.with_name("calib.json.bak").exists())

    def test_dataset_input_skips_repeated_views_and_warns_when_too_few(self):
        views = board_views(self.K, 5, seed=2)
        path = self.tmp / "ds"
        with Writer(path, "synth") as w:
            for i, image in enumerate(views):
                for k in range(3):                                          # 影片裡同一個畫面連續好幾幀
                    w.add_rgb_image(i + k * 0.1, cv2.cvtColor(image, cv2.COLOR_GRAY2BGR), quality=95)
            w.add_rgb_image(9.0, np.full((480, 640, 3), 128, np.uint8))     # 沒有棋盤
        found, names, size = calib_camera.collect(path, (9, 6), log=lambda *_: None)
        self.assertEqual((len(found), size), (5, (640, 480)))
        out = self.tmp / "calib.json"
        code, text = run(calib_camera.main, path, "--calib", out, "--dry-run")
        self.assertEqual(code, 0, text)
        self.assertIn("少於 10 張", text)
        self.assertFalse(out.exists())                                      # --dry-run 不寫檔

    def test_distortion_is_recovered_from_exact_corners(self):
        rng = np.random.default_rng(3)
        dist = np.array([-0.25, 0.08, 0.001, -0.002, 0.0])
        board = np.zeros((54, 3))
        board[:, :2] = np.mgrid[0:9, 0:6].T.reshape(-1, 2) * 25.0
        views = []
        for _ in range(15):
            rvec = rng.uniform(-0.5, 0.5, 3) * [1, 1, 0.3]
            z = rng.uniform(300, 600)
            tvec = np.array([rng.uniform(-0.25, 0.25) * z, rng.uniform(-0.15, 0.15) * z, z]) - cv2.Rodrigues(rvec)[0] @ [100, 62.5, 0]
            views.append(cv2.projectPoints(board, rvec, tvec, self.K, dist)[0].reshape(-1, 2) + rng.normal(0, 0.1, (54, 2)))
        cam, rms, errors, used = calib_camera.calibrate(views, (9, 6), 25.0, (640, 480))
        self.assertLess(rms, 0.2)
        self.assertLess(abs(cam.fx / 610 - 1), 0.01)
        self.assertAlmostEqual(cam.dist[0], -0.25, delta=0.03)
        self.assertEqual(len(used), 15)


# ---------------------------------------------------------------- 熱像
def true_calib(model: str, scale=(1.0, 1.0)) -> Calib:
    """「真正的」校正：熱像儀歪了大約 2°，焦距和預設值不同。"""
    cal = Calib.nominal()
    th = cal.thermal
    th.model = model
    th.R = cv2.Rodrigues(np.radians([1.2, -1.6, 0.8]))[0].tolist()
    th.fx, th.fy = th.fx * scale[0], th.fy * scale[1]
    return cal


def thermal_points(true: Calib, rng, noise=0.1) -> np.ndarray:
    """9 個遠點（1.5 m）加 4 個近點（30 cm），熱像座標加 noise 格的雜訊。相機有畸變時 u、v 是畸變後的像素。"""
    rows = []
    for z, side in ((1500.0, 3), (300.0, 2)):
        for v in np.linspace(50, 430, side):
            for u in np.linspace(60, 580, side):
                rows.append([u + rng.uniform(-20, 20), v + rng.uniform(-20, 20), z * rng.uniform(0.9, 1.1)])
    uvz = np.array(rows)
    xy = calib_thermal.project(true.thermal, true.camera.K(), uvz) + rng.normal(0, noise, (len(uvz), 2))
    if any(true.camera.dist):
        K = true.camera.K()
        rays = np.linalg.solve(K, np.column_stack([uvz[:, :2], np.ones(len(uvz))]).T).T
        uvz[:, :2] = cv2.projectPoints(rays, np.zeros(3), np.zeros(3), K, np.array(true.camera.dist))[0].reshape(-1, 2)
    return np.column_stack([uvz, xy])


def worst_prediction(th, true: Calib) -> float:
    """相機視野內、15 cm 到 2 m，擬合結果和真值最多差幾格。"""
    grid = np.array([[u, v, z] for z in (150.0, 300.0, 800.0, 2000.0) for u in np.linspace(20, 620, 7) for v in np.linspace(20, 460, 5)])
    K = true.camera.K()
    return float(np.abs(calib_thermal.project(th, K, grid) - calib_thermal.project(true.thermal, K, grid)).max())


class ThermalCalibration(Temp):
    def test_rotation_only_fit_recovers_the_angles(self):
        for model in ("equidistant", "pinhole"):
            with self.subTest(model=model):
                true = true_calib(model)
                start = Calib.nominal()
                start.thermal.model = model
                points = thermal_points(true, np.random.default_rng(5))[:9]
                th, res, rms, before = calib_thermal.fit(points, start, "rotation")
                self.assertGreater(before, 0.4)
                self.assertLess(rms, 0.2)                                   # 只剩下 0.1 格的雜訊
                self.assertEqual(res.shape, (9, 2))
                np.testing.assert_allclose(calib_thermal.angles_deg(th.R), [1.2, -1.6, 0.8], atol=0.5)
                self.assertEqual((th.fx, th.fy, th.cx, th.cy, th.t_mm), (start.thermal.fx, start.thermal.fy, start.thermal.cx, start.thermal.cy, start.thermal.t_mm))
                self.assertFalse(th.nominal)
                self.assertLess(worst_prediction(th, true), 0.25)

    def test_full_fit_recovers_the_focal_lengths(self):
        for model in ("equidistant", "pinhole"):
            with self.subTest(model=model):
                true = true_calib(model, scale=(1.06, 0.95))
                start = Calib.nominal()
                start.thermal.model = model
                points = thermal_points(true, np.random.default_rng(6))
                th, res, rms, before = calib_thermal.fit(points, start, "all")
                self.assertLess(rms, 0.2)
                self.assertLess(abs(th.fx / true.thermal.fx - 1), 0.02)
                self.assertLess(abs(th.fy / true.thermal.fy - 1), 0.02)
                self.assertEqual(th.t_mm, start.thermal.t_mm)               # 位置用 CAD 的值，不動
                # 主點和角度幾乎分不開，個別的數字只能大致對；合起來的對位要準
                np.testing.assert_allclose(calib_thermal.angles_deg(th.R), [1.2, -1.6, 0.8], atol=3.5)
                self.assertLess(worst_prediction(th, true), 0.35)

    def test_camera_distortion_is_removed_first(self):
        true = true_calib("equidistant")
        true.camera.dist = [-0.25, 0.08, 0.0, 0.0, 0.0]
        start = Calib.nominal()
        start.camera.dist = list(true.camera.dist)
        points = thermal_points(true, np.random.default_rng(7), noise=0.0)[:9]
        th, res, rms, before = calib_thermal.fit(points, start, "rotation")
        self.assertLess(rms, 0.01)
        np.testing.assert_allclose(calib_thermal.angles_deg(th.R), [1.2, -1.6, 0.8], atol=0.02)
        start.camera.dist = [0.0] * 5                                       # 不去畸變就對不上
        self.assertGreater(calib_thermal.fit(points, start, "rotation")[2], 0.05)

    def test_too_few_or_badly_placed_points_are_refused(self):
        true = true_calib("equidistant")
        points = thermal_points(true, np.random.default_rng(8))
        with self.assertRaisesRegex(ValueError, "至少要 3 點"):
            calib_thermal.fit(points[:2], Calib.nominal(), "rotation")
        with self.assertRaisesRegex(ValueError, "至少要 9 點"):
            calib_thermal.fit(points[:8], Calib.nominal(), "all")
        with self.assertRaisesRegex(ValueError, "有遠有近"):
            calib_thermal.fit(points[:9], Calib.nominal(), "all")           # 全部都在 1.5 m
        near = points.copy()
        near[:, 0] = 300 + near[:, 0] / 10                                   # 全擠在畫面中間
        with self.assertRaisesRegex(ValueError, "散布"):
            calib_thermal.fit(near, Calib.nominal(), "all")

    def test_csv_in_calibration_file_out(self):
        true = true_calib("equidistant")
        points = thermal_points(true, np.random.default_rng(9))
        csv = self.tmp / "points.csv"
        calib_thermal.append_points(csv, points[:9])
        calib_thermal.append_points(csv, points[9:])
        np.testing.assert_allclose(calib_thermal.read_points(csv), points, atol=0.006)
        other = self.tmp / "other.csv"                                       # 欄位順序不同、有註解
        other.write_text("# 遠點\nx,y,u,v,depth_mm\n" + "\n".join(f"{p[3]},{p[4]},{p[0]},{p[1]},{p[2]}" for p in points), encoding="utf-8")
        np.testing.assert_allclose(calib_thermal.read_points(other), points)

        path = self.tmp / "calib.json"
        code, text = run(calib_thermal.main, csv, "--fit", "rotation", "--calib", path)
        self.assertEqual(code, 0, text)
        self.assertIn("RMS 殘差", text)
        self.assertNotIn("超過 0.5 格", text)
        cal = Calib.load(path)
        self.assertFalse(cal.thermal.nominal)
        self.assertTrue(cal.camera.nominal)
        np.testing.assert_allclose(calib_thermal.angles_deg(cal.thermal.R), [1.2, -1.6, 0.8], atol=0.5)

        bad = points.copy()
        bad[3, 3] += 4.0                                                     # 有一點點錯了
        wrong = self.tmp / "wrong.csv"
        calib_thermal.append_points(wrong, bad)
        code, text = run(calib_thermal.main, wrong, "--calib", path, "--dry-run")
        self.assertIn("超過 0.5 格", text)
        self.assertIn("←", text)

    def test_points_from_a_dataset_with_a_hot_object(self):
        true = true_calib("equidistant")
        spots = [(120.0, 100.0), (500.0, 110.0), (330.0, 380.0), (150.0, 400.0)]     # 熱水杯依序停在相機畫面的這幾個位置
        depth = 400.0
        K = true.camera.K()
        yy, xx = np.mgrid[0:24, 0:32]
        rng = np.random.default_rng(10)
        path = self.tmp / "cup"
        truth = []
        with Writer(path, "synth") as w:
            t = 0.0
            for u, v in spots:
                x, y = calib_thermal.project(true.thermal, K, np.array([[u, v, depth]]))[0]
                truth.append([u, v, depth, x, y])
                scene = np.full((480, 640, 3), 60, np.uint8)
                cv2.circle(scene, (round(u), round(v)), 20, (255, 255, 255), -1)
                for i in range(8):                                           # 停 1 秒（8 幀熱像），再花半秒移到下一個位置
                    heat = 25 + 30 * np.exp(-((xx - x) ** 2 + (yy - y) ** 2) / (2 * 1.2 ** 2)) + rng.normal(0, 0.05, (24, 32))
                    w.add_thermal(t, heat.astype(np.float32))
                    w.add_tof(t + 0.01, np.full((8, 8), depth))
                    w.add_rgb_image(t + 0.02, scene)
                    t += 0.125
                for i in range(4):
                    w.add_thermal(t, (25 + rng.normal(0, 0.05, (24, 32))).astype(np.float32))
                    t += 0.125
            body = np.full((24, 32), 25.0, np.float32)
            body[:, :4] = body[:, 28:] = np.nan                              # 手套的熱像左右各 4 欄沒有資料
            body[10:14, 26:28] = 36.0                                        # 一部分在熱像儀視野外的熱源（旁邊的人）不算
            for i in range(8):
                w.add_thermal(t + i * 0.125, body)

        start = Calib.nominal()
        cands = calib_thermal.candidates(path, start)
        self.assertEqual(len(cands), len(spots))
        np.testing.assert_allclose([[c["x"], c["y"]] for c in cands], np.array(truth)[:, 3:], atol=0.1)
        self.assertEqual([c["depth_mm"] for c in cands], [depth] * 4)

        def click(image, text, width):                                       # 代替滑鼠：點相機畫面裡最亮的那一團的中心
            self.assertEqual((image.shape[0], width), (480, 640))
            ys, xs = np.nonzero(cv2.cvtColor(image[:, :width], cv2.COLOR_BGR2GRAY) > 200)
            return float(xs.mean()), float(ys.mean())

        rows = calib_thermal.pick(cands, start, click, log=lambda *_: None)
        np.testing.assert_allclose(np.array(rows), np.array(truth), atol=1.0)
        th, res, rms, before = calib_thermal.fit(rows, start, "rotation")
        self.assertLess(rms, 0.15)
        np.testing.assert_allclose(calib_thermal.angles_deg(th.R), [1.2, -1.6, 0.8], atol=0.5)
        self.assertEqual(calib_thermal.pick(cands, start, lambda *_: "quit", log=lambda *_: None), [])

    def test_hot_spot_centre_is_found_to_a_fraction_of_a_cell(self):
        yy, xx = np.mgrid[0:24, 0:32]
        for x, y in ((10.3, 8.7), (20.5, 15.0), (16.0, 11.5)):
            heat = 25 + 20 * np.exp(-((xx - x) ** 2 + (yy - y) ** 2) / (2 * 1.0 ** 2))
            got = calib_thermal.hot_spot(heat.astype(np.float32))
            np.testing.assert_allclose(got[:2], (x, y), atol=0.1)
        self.assertIsNone(calib_thermal.hot_spot(np.full((24, 32), 25.0, np.float32)))            # 沒有熱源
        edge = np.full((24, 32), 25.0, np.float32)
        edge[0:2, 5:7] = 60.0
        self.assertIsNone(calib_thermal.hot_spot(edge))                                             # 熱源有一部分在畫面外
        edge[10:12, 20:22] = 33.0                                                                   # 比較涼但完整的那一塊才算
        np.testing.assert_allclose(calib_thermal.hot_spot(edge), (20.5, 10.5, 8.0), atol=1e-4)
        self.assertIsNone(calib_thermal.hot_spot(np.full((24, 32), np.nan, np.float32)))
        turned = np.full((24, 32), 25.0, np.float32)
        turned[:, :4] = turned[:, 28:] = np.nan                                                     # 手套的熱像：左右各 4 欄沒有資料
        turned[10:12, 26:28] = 60.0
        for window in (None, (4, 1, 31, 21)):
            self.assertIsNone(calib_thermal.hot_spot(turned, window=window))                        # 熱源碰到有資料的範圍的邊緣
        turned[10:12, 26:28] = 25.0
        turned[10:12, 20:22] = 33.0
        turned[10, 19] = np.nan                                                                     # 旁邊的壞點不算邊緣
        np.testing.assert_allclose(calib_thermal.hot_spot(turned), (20.5, 10.5, 8.0), atol=1e-4)


# ---------------------------------------------------------------- ToF
def wall(tof, radial: bool, tilt_deg=0.0, dist=500.0, frames=20, noise=0.02, seed=0) -> np.ndarray:
    """平牆的 ToF 讀值 (frames, 8, 8)。radial=True 是斜距。"""
    x, y = check_tof.zone_rays(tof)
    s = math.sin(math.radians(tilt_deg))
    n = np.array([s, 0.3 * s, math.cos(math.radians(tilt_deg))])
    z = dist / (n[0] * x + n[1] * y + n[2])
    if radial:
        z = z / check_tof.zone_cos(tof)
    rng = np.random.default_rng(seed)
    return np.round(z[None] * (1 + rng.normal(0, noise, (frames, 8, 8)))).astype(np.uint16)


class TofChecks(Temp):
    def test_flat_wall_tells_perpendicular_from_slant_range(self):
        tof = Calib.nominal().tof
        for tilt in (0.0, 12.0):
            for radial in (False, True):
                with self.subTest(tilt=tilt, radial=radial):
                    out = check_tof.wall_test(wall(tof, radial, tilt), tof)
                    self.assertIs(out["radial"], radial)
                    self.assertAlmostEqual(out["ratio"], out["expected"] if radial else 1.0, delta=0.03)
                    self.assertAlmostEqual(out["expected"], 1.121, delta=0.002)       # 45° 視角：角落 1/cos = 1.124，中央 1.003
                    self.assertAlmostEqual(out["tilt_deg"], tilt * math.hypot(1, 0.3) if tilt else 0.0, delta=1.5)

    def test_wall_with_invalid_corners_or_something_in_front_gives_no_verdict(self):
        tof = Calib.nominal().tof
        g = wall(tof, False)
        g[:, 0, 0] = 0
        self.assertIsNone(check_tof.wall_test(g, tof)["radial"])
        g = wall(tof, False)
        g[:, 0:3, 5:8] = 250                                                  # 右上角有東西擋著
        out = check_tof.wall_test(g, tof)
        self.assertIsNone(out["radial"])
        self.assertIn("判斷不出來", check_tof.wall_report(out))

    def test_wall_command_writes_the_verdict(self):
        cal = Calib.nominal()
        path, ds = self.tmp / "calib.json", self.tmp / "wall"
        with Writer(ds, "synth") as w:
            for i, g in enumerate(wall(cal.tof, True)):
                w.add_tof(i / 15, g)
        code, text = run(check_tof.main, "wall", ds, "--calib", path)
        self.assertEqual(code, 0, text)
        self.assertIn("斜距", text)
        self.assertFalse(path.exists())                                       # 沒有 --write 不寫檔
        code, text = run(check_tof.main, "wall", ds, "--calib", path, "--write")
        self.assertEqual(code, 0, text)
        saved = Calib.load(path)
        self.assertTrue(saved.tof.radial)
        self.assertTrue(saved.tof.nominal)                                    # 位置和角度還是 CAD 的值

    def test_probe_shows_which_zones_changed_and_on_which_side(self):
        cal = Calib.nominal()
        events = []
        for i in range(60):                                                   # 4 秒，15 幀/秒；2 秒後手從左上角伸進來
            t = i / 15
            grid = np.full((8, 8), 800, np.uint16)
            heat = np.full((24, 32), 25.0, np.float32)
            image = np.full((48, 64, 3), 100, np.uint8)
            if t >= 2.0:
                grid[1:3, 0:2] = 200
                heat[2:8, 0:8] = 33.0
                image[0:16, 0:20] = 220
            events += [Event("tof", t, grid), Event("thermal", t, heat), Event("rgb", t, image)]
        lines = []
        n = check_tof.probe(events, cal, baseline_s=2.0, every=1.0, log=lines.append)
        text = "\n".join(lines)
        self.assertEqual(n, 2)
        self.assertIn("ToF 變近 4 區，集中在畫面左上（欄 0.5、列 1.5）", text)
        self.assertIn("相機的變化集中在畫面左上", text)
        self.assertIn("熱像變熱的地方集中在畫面左上", text)
        self.assertIn("200 mm 的這幾區對到相機畫面", text)
        self.assertIn("  200*  200*  800 ", text)
        mask = check_tof.changed(np.full((8, 8), 800.0), np.where(np.eye(8) > 0, np.nan, 830.0))
        self.assertTrue((mask == (np.eye(8) > 0)).all())                      # 差 30 mm 不算；有效變無效要算
        u, v = check_tof.zone_to_camera(cal, 3.5, 3.5, 300.0)                 # ToF 在相機左邊 41.42 mm
        self.assertAlmostEqual(u, 319.5 - 554.26 * 41.42 / 300, delta=0.1)
        self.assertAlmostEqual(v, 239.5 - 554.26 * 0.76 / 300, delta=0.1)


# ---------------------------------------------------------------- 延遲
def cover_streams(lat: dict, seed=0, toggles=20):
    """模擬反覆蓋住、放開感測頭。每一路有自己的幀率和延遲；回傳 {種類: (收到的時間, 數值)}。"""
    rng = np.random.default_rng(seed)
    flips = 3.0 + 2.3 * np.arange(toggles) + rng.uniform(-0.3, 0.3, toggles)
    end = flips[-1] + 3.0
    spec = {"rgb": (10.0, 120.0, 12.0, 2.0), "tof": (15.0, 600.0, 30.0, 5.0), "thermal": (8.0, 25.0, 31.0, 0.05)}   # 幀率、沒蓋、蓋住、雜訊
    out = {}
    for k, (rate, open_, covered, noise) in spec.items():
        sample = rng.uniform(0, 1 / rate) + np.arange(0, end, 1 / rate)
        state = np.searchsorted(flips, sample) % 2 == 1
        value = np.where(state, covered, open_) + rng.normal(0, noise, len(sample))
        out[k] = (sample + lat[k] + rng.uniform(0, 0.005, len(sample)), value)
    return out


class Lag(Temp):
    LAT = {"rgb": 0.12, "tof": 0.05, "thermal": 0.25}

    def test_known_delays_are_recovered_relative_to_the_camera(self):
        out = measure_lag.measure(cover_streams(self.LAT))
        self.assertEqual(len(out["rgb"]["edges"]), 20)
        self.assertEqual((len(out["tof"]["lags"]), len(out["thermal"]["lags"])), (20, 20))
        self.assertAlmostEqual(out["tof"]["lag"], 0.05 - 0.12, delta=0.03)        # 負的：比相機早到
        self.assertAlmostEqual(out["thermal"]["lag"], 0.25 - 0.12, delta=0.03)    # 正的：比相機晚到
        self.assertLess(out["thermal"]["error"], 0.02)
        text = measure_lag.report(out)
        self.assertIn("距離比相機早到", text)
        self.assertIn("熱像比相機晚到", text)

    def test_stream_without_a_visible_change_is_left_out(self):
        sig = cover_streams(self.LAT, seed=1)
        t, v = sig["thermal"]
        sig["thermal"] = (t, np.full_like(v, 25.0) + np.random.default_rng(0).normal(0, 0.05, len(v)))
        out = measure_lag.measure(sig)
        self.assertIsNone(out["thermal"]["lag"])
        self.assertIsNotNone(out["tof"]["lag"])
        self.assertIn("看不出蓋住和放開的差別", measure_lag.report(out))

    def test_dataset_in_calibration_file_out(self):
        sig = cover_streams(self.LAT, seed=2)
        merged = sorted((t, k, v) for k, (ts, vs) in sig.items() for t, v in zip(ts, vs))
        ds, path = self.tmp / "cover", self.tmp / "calib.json"
        with Writer(ds, "synth") as w:
            for t, k, v in merged:
                if k == "rgb":
                    w.add_rgb_image(t, np.full((48, 64, 3), np.clip(v, 0, 255), np.uint8))
                elif k == "tof":
                    w.add_tof(t, np.full((8, 8), 0 if v < 100 else v))          # 貼太近：整片無效
                else:
                    w.add_thermal(t, np.full((24, 32), v, np.float32))
        code, text = run(measure_lag.main, ds, "--calib", path)
        self.assertEqual(code, 0, text)
        self.assertFalse(path.exists())
        code, text = run(measure_lag.main, ds, "--calib", path, "--write")
        self.assertEqual(code, 0, text)
        lat = Calib.load(path).latency_s
        self.assertEqual(lat["rgb"], 0.0)
        self.assertAlmostEqual(lat["tof"], -0.07, delta=0.03)
        self.assertAlmostEqual(lat["thermal"], 0.13, delta=0.03)


if __name__ == "__main__":
    unittest.main()
