#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""TouchSense wire-protocol test vectors (protocol version 1).

Builds one example of every message type defined in protocol/PROTOCOL.md,
writes each one as a full UART frame to protocol/vectors/, and prints it as hex.

Usage (standard library only, no packages needed):

    py -3 protocol/tools/gen_vectors.py               write vectors/, print hex
    py -3 protocol/tools/gen_vectors.py --full        same, do not shorten long dumps
    py -3 protocol/tools/gen_vectors.py --update-doc  also rewrite the generated
                                                      blocks inside PROTOCOL.md
    py -3 protocol/tools/gen_vectors.py --check       write nothing; fail (exit 1) if
                                                      vectors/ or PROTOCOL.md are stale

The script is the executable form of the spec: when the protocol changes, change
PROTOCOL.md, this file, the two protocol.h (firmware/sensor and firmware/vision, src/core),
the app's GloveProtocol.kt and tools/fake_glove/fake_glove.py together.
"""

import argparse
import hashlib
import struct
import sys
from pathlib import Path

# --------------------------------------------------------------------------- constants

PROTO_VERSION = 1

SOF = b"\xAA\x55"
FRAME_OVERHEAD = 8                 # SOF 2 + type 1 + seq 1 + len 2 + crc 2
MAX_PAYLOAD = 1536                 # THERMAL_FRAME; larger len is never valid
MAX_PAYLOAD_TO_SENSOR = 64         # limit for frames travelling towards the sensor MCU
UART_BAUD = 460800
UART_BYTES_PER_S = UART_BAUD // 10  # 8N1 = 10 bits per byte

# message types
T_STATUS, T_TOF_FRAME, T_THERMAL_FRAME, T_IMU_BATCH = 0x01, 0x02, 0x03, 0x04
T_EVENT, T_PARAM_VALUE, T_LOG = 0x05, 0x06, 0x07
T_TEST_RESULT = 0x08
T_VISION_RESULT, T_PARAM_SET, T_PARAM_GET = 0x20, 0x21, 0x22
T_MODE_SET, T_HAPTIC_TEST, T_STREAM_CTRL = 0x23, 0x24, 0x25
T_TEST_RUN = 0x26
T_HEARTBEAT_SENSOR, T_HEARTBEAT_XIAO, T_CAM_CONFIG = 0x40, 0x41, 0x42

# enums used by the examples (the full lists are in PROTOCOL.md section 7)
LC_RUNNING = 3
FEAT_SHARP, FEAT_THERMAL, FEAT_GRASP = 0x01, 0x02, 0x04
CONN_CONNECTED = 1
BATT_NORMAL = 0
PWR_XIAO_POWERED = 0x04
PAT_NAV, PAT_DANGER, PAT_TEST_CONST = 0x01, 0x20, 0x80
PRIO_P3 = 3
STREAM_TOF, STREAM_THERMAL = 0x01, 0x02
EVT_ALERT_ON = 0x01
ALERT_SHARP = 1
HAZ_BLADE, HAZ_SCISSORS = 1, 4
PARAM_TEMP_HOT_WARN = 0x01
PARAM_ALL = 0xFF
RES_OK = 0
LOG_INFO = 1
XF_PHONE_CTRL, XF_PHONE_VIDEO, XF_CAM_OK, XF_SENSOR_ALIVE = 0x01, 0x02, 0x04, 0x08
CAM_RES_VGA = 1
TI_BATTERY, TI_MOTOR = 0x06, 0x10
TV_PASS = 1
THERMAL_INVALID = -32768

TOF_W = TOF_H = 8
IR_W, IR_H = 32, 24

# --------------------------------------------------------------------------- framing


def crc16_ccitt_false(data, crc=0xFFFF):
    """CRC-16/CCITT-FALSE: poly 0x1021, init 0xFFFF, no reflection, xorout 0x0000."""
    for byte in data:
        crc ^= byte << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021) & 0xFFFF if crc & 0x8000 else (crc << 1) & 0xFFFF
    return crc


def ws81_message(msg_type, seq, payload):
    """WebSocket port 81 layout: type | seq | len | payload."""
    return struct.pack("<BBH", msg_type, seq, len(payload)) + payload


def uart_frame(msg_type, seq, payload):
    """UART layout: SOF | type | seq | len | payload | crc (crc little-endian)."""
    body = ws81_message(msg_type, seq, payload)
    return SOF + body + struct.pack("<H", crc16_ccitt_false(body))


def parse_stream(buf, max_payload=MAX_PAYLOAD):
    """Reference receiver (PROTOCOL.md section 5.7) applied to a complete capture.

    Returns (frames, stats). frames is a list of (type, seq, payload).
    End of buffer is treated like the inter-byte gap timeout: an incomplete
    candidate is abandoned and scanning resumes one byte after its first SOF byte.
    """
    frames = []
    stats = {"garbage": 0, "len_err": 0, "crc_err": 0, "incomplete": 0}
    i, n = 0, len(buf)
    while True:
        j = buf.find(SOF, i)
        if j < 0:
            stats["garbage"] += n - i
            break
        stats["garbage"] += j - i
        if n - j < 6:                               # header not complete
            stats["incomplete"] += 1
            stats["garbage"] += 1
            i = j + 1
            continue
        length = buf[j + 4] | (buf[j + 5] << 8)
        if length > max_payload:                    # false SOF
            stats["len_err"] += 1
            stats["garbage"] += 1
            i = j + 1
            continue
        end = j + 6 + length + 2
        if end > n:                                 # frame not complete
            stats["incomplete"] += 1
            stats["garbage"] += 1
            i = j + 1
            continue
        crc_rx = buf[end - 2] | (buf[end - 1] << 8)
        if crc16_ccitt_false(buf[j + 2:end - 2]) != crc_rx:
            stats["crc_err"] += 1
            stats["garbage"] += 1
            i = j + 1                               # do NOT skip the claimed length
            continue
        frames.append((buf[j + 2], buf[j + 3], bytes(buf[j + 6:end - 2])))
        i = end
    return frames, stats


# --------------------------------------------------------------------------- field packing


def pack_fields(fields):
    """fields: list of (name, struct format without '<', value). Returns (bytes, rows)."""
    out = bytearray()
    rows = []
    for name, fmt, value in fields:
        offset = len(out)
        if fmt == "bytes":
            raw = bytes(value)
        elif isinstance(value, (list, tuple)):
            raw = struct.pack("<" + fmt, *value)
        else:
            raw = struct.pack("<" + fmt, value)
        out += raw
        rows.append((offset, name, raw, value))
    return bytes(out), rows


class Vector:
    def __init__(self, stem, msg_type, seq, name, fields, note):
        self.file = stem + ".uart.bin"
        self.msg_type = msg_type
        self.seq = seq
        self.name = name
        self.note = note
        self.payload, self.rows = pack_fields(fields)
        self.data = uart_frame(msg_type, seq, self.payload)


# --------------------------------------------------------------------------- examples


def tof_example():
    """8 x 8 distances in mm, row-major, index = row * 8 + col. 0 = invalid zone."""
    zones = [400 + 20 * r + 5 * c for r in range(TOF_H) for c in range(TOF_W)]
    zones[3 * TOF_W + 4] = 142          # nearest object
    zones[3 * TOF_W + 3] = 150
    zones[0] = 0                        # invalid zones
    zones[63] = 0
    return zones


def thermal_example():
    """32 x 24 temperatures in degC x 100, row-major, index = row * 32 + col."""
    px = [2400 + 3 * r + 2 * c for r in range(IR_H) for c in range(IR_W)]
    for r in range(10, 14):             # hot object, 62.34 degC
        for c in range(14, 18):
            px[r * IR_W + c] = 6234
    px[0] = -550                        # -5.50 degC, checks sign handling
    px[IR_W * IR_H - 1] = THERMAL_INVALID
    return px


def imu_example(n):
    samples = []
    for i in range(n):
        samples += [100 + i, -200 - i, 8192, 10 * i, -10 * i, 3]   # ax ay az gx gy gz
    return samples


def build_vectors():
    imu_n = 13
    log_text = "tof ok 15Hz".encode("utf-8")
    v = []

    v.append(Vector("01_status", T_STATUS, 0x2A, "STATUS", [
        ("proto_ver", "B", PROTO_VERSION),
        ("lifecycle", "B", LC_RUNNING),
        ("info_mode", "B", FEAT_SHARP | FEAT_THERMAL | FEAT_GRASP),
        ("conn_state", "B", CONN_CONNECTED),
        ("batt_stage", "B", BATT_NORMAL),
        ("batt_pct", "B", 87),
        ("batt_mv", "H", 4012),
        ("power_flags", "B", PWR_XIAO_POWERED),
        ("pattern_id", "B", PAT_NAV),
        ("active_prio", "B", PRIO_P3),
        ("stream_flags", "B", STREAM_TOF | STREAM_THERMAL),
        ("error_flags", "I", 0),
        ("uptime_ms", "I", 123456),
        ("uart_crc_err", "H", 2),
        ("uart_seq_lost", "H", 1),
        ("duty_cap", "B", 255 * 3000 // 4012),
        ("fw_major", "B", 0),
        ("fw_minor", "B", 1),
        ("fw_patch", "B", 0),
    ], "RUNNING、三個功能全開、已連線、電量 87%（4012 mV）、無錯誤、韌體 0.1.0。"))

    v.append(Vector("02_tof_frame", T_TOF_FRAME, 0x2B, "TOF_FRAME", [
        ("dist_mm[64]", "64H", tof_example()),
    ], "背景為 400 + 20 × row + 5 × col；zone 28（row 3、col 4）為最近物體 142 mm；"
       "zone 0 與 zone 63 無效（0）。"))

    v.append(Vector("03_thermal_frame", T_THERMAL_FRAME, 0x2C, "THERMAL_FRAME", [
        ("temp_c100[768]", "768h", thermal_example()),
    ], "背景為 2400 + 3 × row + 2 × col；row 10–13、col 14–17 為 62.34 ℃ 的熱區；"
       "pixel 0 為 −5.50 ℃；pixel 767 為無效值（−32768）。"))

    v.append(Vector("04_imu_batch", T_IMU_BATCH, 0x2D, "IMU_BATCH", [
        ("t_first_ms", "I", 123400),
        ("first_index", "H", 2600),
        ("n", "B", imu_n),
        ("odr_hz", "B", 104),
        ("accel_fs_g", "B", 4),
        ("gyro_fs_125dps", "B", 16),
        ("samples[13] (ax,ay,az,gx,gy,gz)", "%dh" % (6 * imu_n), imu_example(imu_n)),
    ], "13 筆取樣（125 ms）；加速度 ±4 g、陀螺儀 ±2000 dps；"
       "第 i 筆為 (100+i, −200−i, 8192, 10i, −10i, 3)。"))

    v.append(Vector("05_event", T_EVENT, 0x2E, "EVENT", [
        ("t_ms", "I", 123460),
        ("event_id", "B", EVT_ALERT_ON),
        ("a", "B", ALERT_SHARP),
        ("b", "B", HAZ_BLADE),
        ("c", "B", PAT_DANGER),
        ("v1", "h", 0),
        ("v2", "H", 142),
        ("v3", "I", 1234),
    ], "EVT_ALERT_ON：尖銳物警示（blade），距離 142 mm，由影像幀 1234 觸發，"
       "呈現樣式 PAT_DANGER。"))

    v.append(Vector("06_param_value", T_PARAM_VALUE, 0x2F, "PARAM_VALUE", [
        ("param_id", "B", PARAM_TEMP_HOT_WARN),
        ("result", "B", RES_OK),
        ("reserved", "H", 0),
        ("value", "i", 5500),
    ], "回覆 TEMP_HOT_WARN = 55.00 ℃，結果 OK。"))

    v.append(Vector("07_log", T_LOG, 0x30, "LOG", [
        ("level", "B", LOG_INFO),
        ("text", "bytes", log_text),
    ], "INFO 等級，文字為 \"tof ok 15Hz\"（UTF-8，無結尾 NUL）。"))

    v.append(Vector("08_test_result", T_TEST_RESULT, 0x31, "TEST_RESULT", [
        ("item", "B", TI_BATTERY),
        ("verdict", "B", TV_PASS),
        ("value", "H", 3899),
        ("text", "bytes", "電池 3.90 V".encode("utf-8")),
    ], "電池檢查正常，3899 mV，說明文字為 \"電池 3.90 V\"（UTF-8，無結尾 NUL）。"))

    v.append(Vector("20_vision_result", T_VISION_RESULT, 0x10, "VISION_RESULT（n = 2）", [
        ("frame_id", "H", 1234),
        ("infer_ms", "H", 23),
        ("capture_ms", "I", 987654),
        ("n", "B", 2),
        ("det[0] (class,conf,cx,cy,w,h)", "6B", [HAZ_BLADE, 230, 128, 140, 60, 22]),
        ("det[1] (class,conf,cx,cy,w,h)", "6B", [HAZ_SCISSORS, 141, 40, 200, 50, 48]),
    ], "影像幀 1234，推論 23 ms，兩筆偵測：blade（信心 230/255）與 scissors（141/255）。"))

    v.append(Vector("20_vision_result_empty", T_VISION_RESULT, 0x11, "VISION_RESULT（n = 0）", [
        ("frame_id", "H", 1235),
        ("infer_ms", "H", 21),
        ("capture_ms", "I", 987754),
        ("n", "B", 0),
    ], "影像幀 1235 沒有偵測到任何東西。這則訊息仍然必須送出（第 10.2 節）。"))

    v.append(Vector("21_param_set", T_PARAM_SET, 0x12, "PARAM_SET", [
        ("param_id", "B", PARAM_TEMP_HOT_WARN),
        ("reserved0", "B", 0),
        ("reserved1", "H", 0),
        ("value", "i", 5500),
    ], "把 TEMP_HOT_WARN 設為 55.00 ℃。"))

    v.append(Vector("22_param_get", T_PARAM_GET, 0x13, "PARAM_GET", [
        ("param_id", "B", PARAM_ALL),
    ], "讀取全部參數（0xFF）。"))

    v.append(Vector("23_mode_set", T_MODE_SET, 0x14, "MODE_SET", [
        ("info_mode", "B", FEAT_SHARP | FEAT_THERMAL),
    ], "開啟尖銳物與熱像，關閉輔助抓取。"))

    v.append(Vector("24_haptic_test", T_HAPTIC_TEST, 0x15, "HAPTIC_TEST", [
        ("tag", "H", 7),
        ("pattern_id", "B", PAT_TEST_CONST),
        ("unit_10ms", "B", 15),
        ("duration_ms", "H", 500),
        ("duty[6]", "6B", [0, 160, 0, 0, 0, 0]),
    ], "試次標籤 7：ERM2 以 duty 160 持續震動 500 ms（PAT_TEST_CONST）。"))

    v.append(Vector("25_stream_ctrl", T_STREAM_CTRL, 0x16, "STREAM_CTRL", [
        ("stream_flags", "B", STREAM_TOF | STREAM_THERMAL),
    ], "開啟 ToF 與熱像串流，關閉 IMU 與 LOG。"))

    v.append(Vector("26_test_run", T_TEST_RUN, 0x17, "TEST_RUN", [
        ("item", "B", TI_MOTOR),
        ("arg", "B", 3),
        ("value", "B", 160),
        ("reserved", "B", 0),
        ("ms", "H", 500),
    ], "讓 ERM3 以強度 160 震動 500 ms。"))

    v.append(Vector("40_heartbeat_sensor", T_HEARTBEAT_SENSOR, 0x80, "HEARTBEAT（感測端 → XIAO）", [
        ("proto_ver", "B", PROTO_VERSION),
        ("batt_stage", "B", BATT_NORMAL),
        ("batt_pct", "B", 87),
        ("reserved", "B", 0),
    ], "協定版本 1，電量階段 NORMAL，87%。"))

    v.append(Vector("41_heartbeat_xiao", T_HEARTBEAT_XIAO, 0x90, "HEARTBEAT（XIAO → 感測端與手機）", [
        ("proto_ver", "B", PROTO_VERSION),
        ("flags", "B", XF_PHONE_CTRL | XF_PHONE_VIDEO | XF_CAM_OK | XF_SENSOR_ALIVE),
        ("fps", "B", 10),
        ("rssi_dbm", "b", -52),
        ("uptime_ms", "I", 120034),
        ("uart_crc_err", "H", 0),
        ("uart_seq_lost", "H", 0),
        ("cam_resolution", "B", CAM_RES_VGA),
        ("cam_quality", "B", 12),
        ("cam_target_fps", "B", 10),
        ("fw_major", "B", 0),
        ("fw_minor", "B", 1),
        ("fw_patch", "B", 0),
    ], "手機兩條 WebSocket 都已連線、相機正常、感測端有回應；實際 10 fps、RSSI −52 dBm；"
       "相機設定 VGA／品質 12／目標 10 fps。"))

    v.append(Vector("42_cam_config", T_CAM_CONFIG, 0x17, "CAM_CONFIG", [
        ("resolution", "B", CAM_RES_VGA),
        ("jpeg_quality", "B", 12),
        ("target_fps", "B", 10),
        ("reserved", "B", 0),
    ], "VGA、JPEG 品質 12、目標 10 fps。這則訊息只會出現在 WebSocket 81 上，"
       "UART 形式的檔案僅供編解碼測試。"))
    return v


def by_file(vectors, stem):
    return next(x for x in vectors if x.file == stem + ".uart.bin")


WS82_FILE = "82_video_frame.ws82.bin"
WS82_FRAME_ID = 1234
WS82_CAPTURE_MS = 987654
WS82_JPEG = b"\xFF\xD8\xFF\xD9"      # SOI + EOI only: tests the header, not a real image


def build_ws82():
    return struct.pack("<HI", WS82_FRAME_ID, WS82_CAPTURE_MS) + WS82_JPEG


RESYNC_FILE = "90_resync_stream.uart.bin"


def build_resync_stream(vectors):
    """A byte stream as the sensor MCU could see it on its RX pin. Returns (bytes, expected)."""
    hb = by_file(vectors, "41_heartbeat_xiao")
    vis = by_file(vectors, "20_vision_result_empty")
    mode = by_file(vectors, "23_mode_set")
    pset = by_file(vectors, "21_param_set")
    hap = by_file(vectors, "24_haptic_test")

    corrupted = bytearray(mode.data)
    corrupted[6] ^= 0x01                 # flip one payload bit; CRC no longer matches

    parts = [
        b"ESP-ROM:esp32s3-20210327\r\n",              # stands in for boot garbage
        b"\x00\xFF\xAA\x00",                          # lone 0xAA, not a SOF
        hb.data,                                      # 1st valid frame
        b"\xAA\x55\x02\x07\x10\x00\x11\x22\x33",      # false SOF claiming len = 16 ...
        vis.data,                                     # ... which overlaps this valid frame
        b"\xAA\x55\x03\x01\xFF\xFF",                  # false SOF, len 65535 > maximum
        bytes(corrupted),                             # real frame with a bit error
        b"\xAA" + pset.data,                          # 0xAA directly before a real SOF
        hap.data[:10],                                # frame cut off at end of capture
    ]
    expected = [(x.msg_type, x.seq, x.payload) for x in (hb, vis, pset)]
    return b"".join(parts), expected


# --------------------------------------------------------------------------- bandwidth

IMU_NOMINAL_N = 13
LOG_MAX_PAYLOAD = 128
TEST_MAX_PAYLOAD = 184
VISION_MAX_PAYLOAD = 9 + 6 * 3

# (name, payload length, messages per second, part of the normal load?)
BUDGET_SENSOR_TX = [
    ("STATUS", 28, 5, True),
    ("TOF_FRAME", 128, 15, True),
    ("THERMAL_FRAME", 1536, 4, True),
    ("HEARTBEAT 0x40", 4, 5, True),
    ("IMU_BATCH（n = 13，僅錄製時）", 10 + 12 * IMU_NOMINAL_N, 8, False),
    ("EVENT（假設每秒 5 則）", 16, 5, False),
    ("PARAM_VALUE（假設每秒 10 則）", 8, 10, False),
    ("LOG（上限每秒 10 則、每則 128 bytes）", LOG_MAX_PAYLOAD, 10, False),
    ("TEST_RESULT（上限每秒 10 則、每則 184 bytes）", TEST_MAX_PAYLOAD, 10, False),
]
BUDGET_XIAO_TX = [
    ("VISION_RESULT（n = 3）", VISION_MAX_PAYLOAD, 10, True),
    ("HEARTBEAT 0x41", 18, 5, True),
    ("PARAM_SET（上限每秒 10 則）", 8, 10, False),
    ("PARAM_GET（假設每秒 1 則）", 1, 1, False),
    ("MODE_SET（假設每秒 1 則）", 1, 1, False),
    ("HAPTIC_TEST（假設每秒 1 則）", 12, 1, False),
    ("STREAM_CTRL（假設每秒 1 則）", 1, 1, False),
    ("TEST_RUN（假設每秒 2 則）", 6, 2, False),
]


def budget_totals(rows):
    normal = sum((p + FRAME_OVERHEAD) * hz for _, p, hz, base in rows if base)
    worst = sum((p + FRAME_OVERHEAD) * hz for _, p, hz, _ in rows)
    return normal, worst


def pct(n):
    return "%.2f%%" % (100.0 * n / UART_BYTES_PER_S)


def md_budget():
    out = []
    for title, rows in (("感測端 TX（GPIO 17）→ XIAO RX（D7）", BUDGET_SENSOR_TX),
                        ("XIAO TX（D6）→ 感測端 RX（GPIO 18）", BUDGET_XIAO_TX)):
        normal, worst = budget_totals(rows)
        out.append("**%s**" % title)
        out.append("")
        out.append("| 訊息 | payload (bytes) | UART 封包 (bytes) | 頻率 (Hz) | bytes/s | 計入常態 |")
        out.append("| --- | ---: | ---: | ---: | ---: | --- |")
        for name, p, hz, base in rows:
            out.append("| %s | %d | %d | %d | %d | %s |" % (
                name, p, p + FRAME_OVERHEAD, hz, (p + FRAME_OVERHEAD) * hz, "是" if base else "否"))
        out.append("| **常態合計** | | | | **%d** | 佔 %d bytes/s 的 %s |" % (
            normal, UART_BYTES_PER_S, pct(normal)))
        out.append("| **全部同時發生的合計** | | | | **%d** | 佔 %d bytes/s 的 %s |" % (
            worst, UART_BYTES_PER_S, pct(worst)))
        out.append("")
    return "\n".join(out).rstrip("\n")


# --------------------------------------------------------------------------- output helpers

SHORTEN_ABOVE = 256


def hexdump(data, full=True):
    lines = []

    def row(offset):
        chunk = data[offset:offset + 16]
        lines.append("%04X  %s" % (offset, " ".join("%02X" % b for b in chunk)))

    if full or len(data) <= SHORTEN_ABOVE:
        for off in range(0, len(data), 16):
            row(off)
    else:
        head_end = 48
        tail_start = ((len(data) - 1) // 16 - 1) * 16
        for off in range(0, head_end, 16):
            row(off)
        lines.append("....  (%d bytes omitted, offsets 0x%04X-0x%04X)" % (
            tail_start - head_end, head_end, tail_start - 1))
        for off in range(tail_start, len(data), 16):
            row(off)
    return "\n".join(lines)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def fmt_value(value):
    if isinstance(value, (bytes, bytearray)):
        return '"%s"' % bytes(value).decode("utf-8")
    if isinstance(value, (list, tuple)):
        if len(value) <= 8:
            return ", ".join(str(x) for x in value)
        return ", ".join(str(x) for x in value[:6]) + ", …（共 %d 個）" % len(value)
    return str(value)


def fmt_raw(raw):
    if len(raw) <= 12:
        return " ".join("%02X" % b for b in raw)
    return " ".join("%02X" % b for b in raw[:12]) + " …"


def md_lengths(vectors):
    out = ["| type | 訊息 | payload (bytes) | UART 封包 (bytes) | 範例檔 |",
           "| --- | --- | ---: | ---: | --- |"]
    for x in vectors:
        out.append("| `0x%02X` | %s | %d | %d | `%s` |" % (
            x.msg_type, x.name, len(x.payload), len(x.data), x.file))
    return "\n".join(out)


def md_examples(vectors, ws82, stream, expected, stats):
    out = []
    for x in vectors:
        crc = crc16_ccitt_false(x.data[2:-2])
        out.append("#### `%s` — %s" % (x.file, x.name))
        out.append("")
        out.append(x.note)
        out.append("")
        out.append("`type` = 0x%02X、`seq` = 0x%02X、`len` = %d、`crc` = 0x%04X"
                   "（線上順序 `%02X %02X`）；整個 UART 封包 %d bytes。" % (
                       x.msg_type, x.seq, len(x.payload), crc, x.data[-2], x.data[-1], len(x.data)))
        out.append("")
        out.append("```text")
        out.append(hexdump(x.data, full=False))
        out.append("```")
        out.append("")
        if len(x.data) > SHORTEN_ABOVE:
            out.append("上面的傾印省略了中段，完整內容以檔案為準。檔案 SHA-256：`%s`。" % sha256(x.data))
            out.append("")
        out.append("| payload 位移 | 欄位 | 位元組 | 值 |")
        out.append("| ---: | --- | --- | --- |")
        for offset, name, raw, value in x.rows:
            out.append("| %d | `%s` | `%s` | %s |" % (offset, name, fmt_raw(raw), fmt_value(value)))
        out.append("")

    out.append("#### `%s` — WebSocket 82 影像訊息" % WS82_FILE)
    out.append("")
    out.append("`frame_id` = %d、`capture_ms` = %d，後面接 4 bytes 的假 JPEG（只有 SOI 與 EOI，"
               "用來測試標頭解析，不是可以解碼的影像）。這個檔案是 WebSocket 82 的訊息內容，"
               "沒有 SOF 也沒有 CRC。" % (WS82_FRAME_ID, WS82_CAPTURE_MS))
    out.append("")
    out.append("```text")
    out.append(hexdump(ws82))
    out.append("```")
    out.append("")

    out.append("#### `%s` — 重新同步測試串流" % RESYNC_FILE)
    out.append("")
    out.append("這個檔案模擬感測端 RX 腳上可能出現的一段位元組（共 %d bytes），用來測試第 5.7 節的"
               "接收演算法。內容依序為：一段開機文字、一個落單的 `0xAA`、一個正確的 HEARTBEAT `0x41`、"
               "一個宣稱 `len` = 16 的假 SOF（它宣稱的範圍蓋到下一個封包）、一個正確的 VISION_RESULT"
               "（n = 0）、一個 `len` = 65535 的假 SOF、一個 payload 有位元錯誤的 MODE_SET、"
               "一個前面多了一個 `0xAA` 的正確 PARAM_SET，最後是一個被截斷的 HAPTIC_TEST。" % len(stream))
    out.append("")
    out.append("```text")
    out.append(hexdump(stream))
    out.append("```")
    out.append("")
    out.append("正確的接收端必須恰好交出下列 %d 個封包，順序相同：" % len(expected))
    out.append("")
    out.append("| # | type | seq | payload (bytes) |")
    out.append("| ---: | --- | --- | ---: |")
    for k, (t, s, p) in enumerate(expected, 1):
        out.append("| %d | `0x%02X` | `0x%02X` | %d |" % (k, t, s, len(p)))
    out.append("")
    out.append("參考實作（本腳本的 `parse_stream`，把檔案結尾視同位元組間隔逾時）得到的統計為："
               "CRC 錯誤 %d 次、`len` 超過上限 %d 次、未收完而放棄 %d 次、丟棄的位元組 %d 個。"
               "以 1536 或 64 作為長度上限，結果相同。" % (
                   stats["crc_err"], stats["len_err"], stats["incomplete"], stats["garbage"]))
    return "\n".join(out)


# --------------------------------------------------------------------------- doc blocks


def replace_block(text, name, body):
    begin = "<!-- GEN:BEGIN %s -->" % name
    end = "<!-- GEN:END %s -->" % name
    a = text.find(begin)
    b = text.find(end)
    if a < 0 or b < 0 or b < a:
        raise SystemExit("PROTOCOL.md: markers for block '%s' not found" % name)
    return text[:a + len(begin)] + "\n" + body + "\n" + text[b:]


def render_doc(text, blocks):
    for name, body in blocks.items():
        text = replace_block(text, name, body)
    return text


# --------------------------------------------------------------------------- self-test


def self_test(vectors, ws82, stream, expected):
    assert crc16_ccitt_false(b"123456789") == 0x29B1, "CRC check value must be 0x29B1"
    assert crc16_ccitt_false(b"") == 0xFFFF
    for x in vectors:
        assert x.data[:2] == SOF
        assert len(x.data) == len(x.payload) + FRAME_OVERHEAD
        assert len(x.payload) <= MAX_PAYLOAD
        frames, stats = parse_stream(x.data)
        assert frames == [(x.msg_type, x.seq, x.payload)], x.file
        assert stats == {"garbage": 0, "len_err": 0, "crc_err": 0, "incomplete": 0}, x.file
        if 0x20 <= x.msg_type < 0x40 or x.msg_type == T_HEARTBEAT_XIAO:
            assert len(x.payload) <= MAX_PAYLOAD_TO_SENSOR, x.file
    # CRC residue property: running the CRC over the frame body plus the CRC sent
    # high byte first gives 0. (On the wire the CRC is low byte first.)
    body = vectors[0].data[2:-2]
    crc = crc16_ccitt_false(body)
    assert crc16_ccitt_false(body + bytes([crc >> 8, crc & 0xFF])) == 0
    # payload lengths used by the bandwidth budget must match the real vectors
    lengths = {x.file: len(x.payload) for x in vectors}
    assert lengths["01_status.uart.bin"] == 28
    assert lengths["02_tof_frame.uart.bin"] == 128
    assert lengths["03_thermal_frame.uart.bin"] == 1536 == MAX_PAYLOAD
    assert lengths["04_imu_batch.uart.bin"] == 10 + 12 * IMU_NOMINAL_N
    assert lengths["05_event.uart.bin"] == 16
    assert lengths["06_param_value.uart.bin"] == 8
    assert lengths["20_vision_result.uart.bin"] == 9 + 6 * 2
    assert lengths["20_vision_result_empty.uart.bin"] == 9
    assert lengths["21_param_set.uart.bin"] == 8
    assert lengths["22_param_get.uart.bin"] == 1
    assert lengths["23_mode_set.uart.bin"] == 1
    assert lengths["24_haptic_test.uart.bin"] == 12
    assert lengths["25_stream_ctrl.uart.bin"] == 1
    assert lengths["26_test_run.uart.bin"] == 6
    assert lengths["40_heartbeat_sensor.uart.bin"] == 4
    assert lengths["41_heartbeat_xiao.uart.bin"] == 18
    assert lengths["42_cam_config.uart.bin"] == 4
    assert struct.unpack("<HI", ws82[:6]) == (WS82_FRAME_ID, WS82_CAPTURE_MS)
    # resynchronisation stream: both length limits must give the same frames
    stats = None
    for limit in (MAX_PAYLOAD, MAX_PAYLOAD_TO_SENSOR):
        frames, stats = parse_stream(stream, limit)
        assert frames == expected, "resync stream decoded wrongly (limit %d)" % limit
        assert stats["crc_err"] == 2 and stats["len_err"] == 1 and stats["incomplete"] == 1
    return stats


# --------------------------------------------------------------------------- main


def main():
    here = Path(__file__).resolve().parent
    ap = argparse.ArgumentParser(description="Generate TouchSense protocol test vectors.")
    ap.add_argument("--out", type=Path, default=here.parent / "vectors", help="output directory")
    ap.add_argument("--doc", type=Path, default=here.parent / "PROTOCOL.md", help="spec file")
    ap.add_argument("--full", action="store_true", help="print long frames in full")
    ap.add_argument("--update-doc", action="store_true", help="rewrite generated blocks in the spec")
    ap.add_argument("--check", action="store_true", help="verify vectors and spec, write nothing")
    args = ap.parse_args()

    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    vectors = build_vectors()
    ws82 = build_ws82()
    stream, expected = build_resync_stream(vectors)
    stats = self_test(vectors, ws82, stream, expected)

    files = [(x.file, x.data) for x in vectors] + [(WS82_FILE, ws82), (RESYNC_FILE, stream)]
    blocks = {
        "lengths": md_lengths(vectors),
        "budget": md_budget(),
        "examples": md_examples(vectors, ws82, stream, expected, stats),
    }

    if args.check:
        problems = []
        for name, data in files:
            path = args.out / name
            if not path.is_file():
                problems.append("missing: %s" % path)
            elif path.read_bytes() != data:
                problems.append("differs: %s" % path)
        extra = sorted(p.name for p in args.out.glob("*.bin")) if args.out.is_dir() else []
        for name in extra:
            if name not in {f for f, _ in files}:
                problems.append("unexpected file: %s" % (args.out / name))
        text = args.doc.read_text(encoding="utf-8")
        if render_doc(text, blocks) != text:
            problems.append("generated blocks in %s are stale (run --update-doc)" % args.doc)
        for line in problems:
            print("CHECK FAILED: " + line)
        if not problems:
            print("check OK: %d vector files and %s are up to date" % (len(files), args.doc.name))
        return 1 if problems else 0

    args.out.mkdir(parents=True, exist_ok=True)
    for name, data in files:
        (args.out / name).write_bytes(data)
        print("%s  (%d bytes)  sha256 %s" % (name, len(data), sha256(data)))
        print(hexdump(data, full=args.full))
        print()

    for title, rows in (("sensor TX -> XIAO RX", BUDGET_SENSOR_TX), ("XIAO TX -> sensor RX", BUDGET_XIAO_TX)):
        normal, worst = budget_totals(rows)
        print("bandwidth %-22s normal %5d B/s (%s)   everything at once %5d B/s (%s)   capacity %d B/s" % (
            title, normal, pct(normal), worst, pct(worst), UART_BYTES_PER_S))

    if args.update_doc:
        text = args.doc.read_text(encoding="utf-8")
        new_text = render_doc(text, blocks)
        if new_text != text:
            args.doc.write_text(new_text, encoding="utf-8", newline="\n")
        print("updated generated blocks in %s" % args.doc)

    print("self-test OK: CRC-16/CCITT-FALSE(\"123456789\") = 0x%04X, %d files written to %s" % (
        crc16_ccitt_false(b"123456789"), len(files), args.out))
    return 0


if __name__ == "__main__":
    sys.exit(main())
