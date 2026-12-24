"""假手套：在電腦上模擬手套的 WebSocket 81（控制）與 82（影像），讓 App 在沒有手套時也能測。只用 Python 內建模組。

    python fake_glove.py            模擬器裡的 App 填位址 10.0.2.2

執行後輸入指令改變手套的狀態（按 Enter 送出）；沒有輸入視窗時加 --cmd 9081，從那個埠送指令。

    python fake_glove.py --scene D:/TouchSense/fusion/data/synth_cup_300
        重播一個融合資料集（tools/pc_vision/fusion 的 dataset 格式）：相機、ToF、熱像照錄下來的時間送出，播完從頭再來。
        三路資料來自同一個場景，App 的融合畫面才對得起來。執行中也可以用 scene 指令換資料集。
"""
import argparse
import base64
import collections
import hashlib
import json
import math
import os
import re
import socket
import struct
import threading
import time

HELP = """bat 15        電量百分比（255 = 不明）        charge 3    接著 USB（2）＋充電中（1）
stage 1       低電量階段 0–4（1 以上滿 2 秒就關掉 Wi-Fi，回到 0 滿 5 秒才又連得上；4 又沒接 USB 時不再震動）
pattern 32    馬達樣式（1 距離、2 溫度、32 危險；0 = 照警示和距離自動決定）
life 3        狀態（0 啟動、3 運作、6 測試）    err 0x10    錯誤旗標（1 測距、2 熱像、8 電量計、0x10 顯示器）
sensor 0      感測端沒有回應                  cam 0       相機故障
version 2     協定版本                        deaf 3      忽略接下來 3 次功能開關或設定
hot 72        畫面裡的熱物溫度（°C）             side 1      熱物在左 0、右 1（dist 不到 150 時，真手套會把右邊的算成正前方）
cold 2        畫面裡的冷物溫度（在熱物的另一邊）   dist 230    最近物體的距離（mm，0 = 沒有）
dir 1         最近物體在手中心的左 0、前 1、右 2（右邊要 dist 210 以上才看得到，和真手套一樣）
img C:/a.jpg  相機看到的照片（img 後面空白 = 沒有影像）
scene D:/x    重播融合資料集的相機、ToF、熱像（scene 後面空白 = 停止重播）
seen          App 最後回報的辨識結果
rssi -80      手套收到的訊號（dBm，0 = 不明）  silent 1    連著但不送資料
drop          中斷連線
down 1        關機（拒絕連線）                show        列出目前的值"""

glove = dict(bat=87, stage=0, charge=0, pattern=0, life=3, err=0, sensor=1, cam=1, version=1, deaf=0, silent=0, down=0, mode=7, hot=31, side=0, cold=25, dist=230, dir=1, streams=0, rssi=-52)
# 指令可以設的範圍，超出去封包會裝不下；沒列的是 0–255
LIMITS = dict(stage=(0, 4), charge=(0, 3), life=(0, 6), err=(0, 0xFFFFFFFF), sensor=(0, 1), cam=(0, 1), silent=(0, 1), down=(0, 1), mode=(0, 7),
              hot=(-40, 300), cold=(-40, 300), side=(0, 1), dist=(0, 65535), dir=(0, 2), streams=(0, 3), rssi=(-128, 127))
# 設定的編號 → 最小、最大、預設（和 firmware/sensor/src/core/params.cpp 相同）
PARAMS = {1: (2500, 15000, 5000), 2: (2500, 15000, 6000), 3: (-2000, 2000, 500), 4: (0, 1000, 300), 5: (50, 1000, 150),
          6: (0, 200, 20), 7: (0, 255, 128), 8: (0, 0x3A, 0x3A), 9: (64, 255, 255), 10: (0, 1, 1)}
params = {i: default for i, (_, _, default) in PARAMS.items()}
TEST_MODE = 0x40                                 # 也用設定的訊息開關，但不是會保存的設定：1 進入測試狀態、0 離開
alerts = set()                                   # 進行中的警示：1 = 尖銳物，2 = 高溫預警，3 = 高溫強預警，4 = 低溫
near = False                                     # 物體在警戒距離內（有遲滯）
saving = False                                   # 低電量，Wi-Fi 關著
settled = 0.0                                    # saving 和電量階段最後一次相符的時間
phone = None
shots = collections.deque(maxlen=60)             # 最近送出的畫面，各是什麼時候
picture = b""                                    # 相機看到的 JPEG
scene = None                                     # 重播中的資料集：[(秒, 種類, 內容)]，依時間排序
viewers = []                                     # 影像（82 埠）的連線，重播時由 play 送
results = dict(count=0, at=0.0, last=b"", votes=[0, 0, 0])
lock = threading.Lock()
start = time.monotonic()


def frame(data):
    n = len(data)
    return (bytes([0x82, n]) if n < 126 else struct.pack(">BBH", 0x82, 126, n) if n < 65536 else struct.pack(">BBQ", 0x82, 127, n)) + data


def message(kind, seq, payload):
    return frame(struct.pack("<BBH", kind, seq & 255, len(payload)) + payload)


def thermal():
    """25 °C 的背景加一個熱物，單位 °C × 100。和真手套一樣，左右各 4 欄沒有資料（−32768）。"""
    x0, hot, cold = (24 if glove["side"] else 7), glove["hot"], glove["cold"]
    out = []
    for i in range(768):
        if not 4 <= i % 32 < 28:
            out.append(-32768)
            continue
        d = ((i % 32 - x0) ** 2 + (i // 32 - 11) ** 2) ** 0.5
        c = ((i % 32 - (31 - x0)) ** 2 + (i // 32 - 11) ** 2) ** 0.5
        t = hot if d <= 1.5 else cold if c <= 1.5 else 25 + (hot - 25) * max(0.0, 1 - d / 8) ** 2 + (cold - 25) * max(0.0, 1 - c / 8) ** 2
        out.append(int(100 * t))
    return struct.pack("<768h", *out)


def distance():
    """8 × 8 區，單位 mm：一個 2 區寬的物體，在手中心左邊 8 cm、正前方或右邊 8 cm，後面是 1.5 m 的牆。"""
    # ToF 在手中心左邊 36 mm、朝左歪 1°，一區 5.625°（firmware/sensor/src/core/sense.h）
    angle = math.degrees(math.atan2((-80, 0, 80)[glove["dir"]] + 36, glove["dist"] or 1)) + 1
    x0 = min(max(round(3 + angle / 5.625), 0), 7)
    return struct.pack("<64H", *(glove["dist"] if glove["dist"] and x0 <= i % 8 <= x0 + 1 and 2 <= i // 8 <= 5 else 1500 if glove["dist"] else 0 for i in range(64)))


def stale():
    return time.monotonic() - results["at"] > 0.5


def running():
    """開機中和測試狀態沒有警示、不報距離，也不收功能開關。"""
    return glove["life"] not in (0, 6)


def save_power(now):
    """和相機板一樣：低電量滿 2 秒就關掉 Wi-Fi，電量恢復正常滿 5 秒才重新開機。感測端沒有回應時不知道電量，維持原樣。"""
    global saving, settled
    low = glove["stage"] > 0 if glove["sensor"] else saving
    if low == saving:
        settled = now
    elif now - settled > (2 if low else 5):
        saving = low


def off():
    """連不上：關機，或低電量關了 Wi-Fi。"""
    return glove["down"] or saving


def over(v, limit, h, was):
    """到門檻就成立，退到「門檻減遲滯」就不成立。往下比的（低溫、距離）把數值和門檻都加負號。"""
    return v >= limit or was and v > limit - h


def update_alerts(up):
    """和韌體一樣的警示規則（firmware/sensor/src/core/glove.cpp 的 updateAlerts）；先開後關。"""
    global near
    t = glove["hot"] * 100
    new = set()
    if running() and glove["mode"] & 2 and not glove["err"] & 2 and glove["stage"] < 2:
        if over(t, params[2], params[4], 3 in alerts):
            new.add(3)
        elif over(t, params[1], params[4], alerts & {2, 3}):
            new.add(2)
        if over(-glove["cold"] * 100, -params[3], params[4], 4 in alerts):
            new.add(4)
    near = glove["dist"] > 0 and over(-glove["dist"], -params[5], params[6], near)
    seen = [v for v in results["votes"] if v]
    if running() and glove["mode"] & 1 and glove["stage"] == 0 and not stale() and not glove["err"] & 1 and near:
        if len(seen) >= (1 if 1 in alerts else 2):   # 和韌體一樣：最近 3 筆有 2 筆看到才警示，全部沒看到才解除
            new.add(1)
    out = [(1, k) for k in new - alerts] + [(2, k) for k in alerts - new]
    alerts.clear()
    alerts.update(new)
    sharp = seen[-1] if seen else 0                  # 最後看到的那一種
    return [struct.pack("<IBBBBhHI", up, e, k, sharp if k == 1 else 0, 32, 0 if k == 1 else glove["cold"] * 100 if k == 4 else t, glove["dist"], 0) for e, k in out]


def pattern():
    """馬達正在播的樣式：用 pattern 指令指定的優先。"""
    guiding = running() and glove["mode"] & 4 and not glove["err"] & 1 and 0 < glove["dist"] <= 800
    empty = glove["stage"] == 4 and not glove["charge"] & 2   # 和韌體的 Glove::muted 一樣：電量用完又沒接 USB，不再有任何震動
    return glove["pattern"] or (0 if empty else 32 if alerts else 1 if guiding else 0)


def streaming(kind):
    """App 要求了這一路，而且感測器正常。熱像從低電量階段二起不開。"""
    if kind == "tof":
        return glove["streams"] & 1 and not glove["err"] & 1
    return glove["streams"] & 2 and not glove["err"] & 2 and glove["stage"] < 2


CHECKS = {2: (1, "熱像、ToF 都有回應"), 3: (1, "線路正常。電量計有回應、OLED 沒回應"), 4: (1, "最低 24.8、平均 25.6、最高 31.0 °C；8 幀/秒，錯誤 0"),
          5: (1, "最近 230 mm，有效區塊 64/64；15 幀/秒，錯誤 0"), 6: (1, "4.08 V、87%"), 7: (2, "0x3C 沒有回應"),
          8: (1, "XIAO→DevKit 正常、DevKit→XIAO 正常"), 9: (1, "相機正常；目前送出 0 幀/秒")}


def run_checks(c):
    """全部檢查：和手套一樣一項一項回報，最後回總結。"""
    for i, (verdict, text) in [*CHECKS.items(), (1, (2, "檢查完成：7 項沒問題、1 項異常"))]:
        time.sleep(0.4)
        try:
            with lock:
                c.sendall(message(8, 0, struct.pack("<BBH", i, verdict, 0) + text.encode()))
        except OSError:
            return


bench = 0   # 每次馬達測試加 1；換成新的測試時，舊的就不再回報「震完」


def run_sequence(c, mine):
    """四顆依序各震半秒，間隔一秒：和韌體一樣，換到哪一顆就回報哪一顆。"""
    try:
        for motor in (2, 4, 5, 6):
            if mine != bench:
                return
            with lock:
                c.sendall(message(8, 0, struct.pack("<BBH", 0x11, 0, motor << 8 | 255)))
            time.sleep(1)
        with lock:
            c.sendall(message(8, 0, struct.pack("<BBH", 0x11, 3, 0)))
    except OSError:
        pass


def run_motor(c, motor, ms, mine):
    """單顆馬達測試：開始、時間到再回報要由人確認。"""
    def report(verdict, value=0, text=""):
        with lock:
            c.sendall(message(8, 0, struct.pack("<BBH", 0x10, verdict, value) + text.encode()))
    try:
        report(0, motor << 8 | 255)
        time.sleep(ms / 1000)
        if mine == bench:
            report(3, 0, "震完了，請確認感覺到的位置和編號一致")
    except OSError:
        pass


def get_param(i):
    return int(glove["life"] == 6) if i == TEST_MODE else params.get(i, 0)


def set_param(i, v):
    """和韌體一樣：超出範圍就改成最接近的值。回傳協定的結果代碼：0 成功、1 改成範圍內的值、2 沒有這個設定、4 拒絕。"""
    if i == TEST_MODE:                           # 韌體在斷線、低電量、感測器異常時會自己離開測試狀態，這裡不會：life 只照指令改
        if v and (glove["life"] not in (2, 3, 6) or glove["stage"]):
            return 4
        if v:
            glove["life"] = 6
        elif glove["life"] == 6:
            glove["life"] = 3
        return 0 if v in (0, 1) else 1
    if i not in PARAMS:
        return 2
    lo, hi, _ = PARAMS[i]
    new = v & hi if i == 8 else min(max(v, lo), hi)  # 8 是馬達開關，一個位元一顆：不存在的馬達直接清掉
    if i == 8 and not new or i == 1 and new >= params[2] or i == 2 and new <= params[1]:
        return 4
    params[i] = new
    return 0 if new == v else 1


def answer(m, c):
    """設定與測試的回覆。"""
    global bench
    def value(i, result):
        return 6, struct.pack("<BBHi", i, result, 0, get_param(i))
    if m[0] == 0x22:
        known = [*params, TEST_MODE]
        return [value(i, 0 if i in known else 2) for i in (known if m[4] == 0xFF else [m[4]])]
    if m[0] == 0x21:
        i, v = m[4], struct.unpack("<i", m[8:12])[0]
        result = set_param(i, v)
        note = {1: f"（改成 {get_param(i)}）", 2: "（沒有這個設定）", 4: "（拒絕）"}.get(result, "")
        print(f"收到設定 {i} = {v}{note}", flush=True)
        return [value(i, result)]
    if m[0] == 0x26:
        print(f"收到測試 0x{m[4]:02X}", flush=True)
        if m[4] == 1:
            threading.Thread(target=run_checks, args=(c,), daemon=True).start()
            return []
        if m[4] == 0x11 and not alerts:
            bench += 1
            threading.Thread(target=run_sequence, args=(c, bench), daemon=True).start()
            return []
        if m[4] == 0x10:
            motor, ms = m[5], struct.unpack("<H", m[8:10])[0] or 500
            print(f"  馬達 {motor}，{ms} ms", flush=True)
            if alerts:
                return [(8, struct.pack("<BBH", 0x10, 5, 0) + "正在危險警示，先移開危險物".encode())]
            bench += 1
            threading.Thread(target=run_motor, args=(c, motor, ms, bench), daemon=True).start()
            return []
        return [(8, struct.pack("<BBH", m[4], 5 if alerts else 0, 0))]
    return []


def beat():
    seq = 0
    while True:
        g, c, up = glove, phone, int((time.monotonic() - start) * 1000)
        save_power(time.monotonic())
        if c and off():
            hang_up(c)
        events = update_alerts(up)
        if c and not g["silent"]:
            fps = sum(time.monotonic() - t < 1 for t in list(shots))
            flags = 0x01 | (0x04 if g["cam"] else 0) | (0x08 if g["sensor"] else 0)
            out = message(0x41, seq, struct.pack("<BBBbIHHBBBBBB", g["version"], flags, fps, g["rssi"], up, 0, 0, 1, 12, 10, 0, 2, 0))
            if g["sensor"]:
                mv = 0 if g["bat"] == 255 else 3300 + g["bat"] * 9
                out += message(0x01, seq, struct.pack("<BBBBBBHBBBBIIHHBBBB", g["version"], g["life"], g["mode"], 1, g["stage"], g["bat"],
                                                      mv, 4 | g["charge"], pattern(), 255, g["streams"], g["err"] | (0x80 if stale() else 0), up, 0, 0, 255, 0, 2, 0))
                for e in events:
                    out += message(0x05, seq, e)
                if streaming("thermal") and not scene:
                    out += message(0x03, seq, thermal())
                if streaming("tof") and not scene:
                    out += message(0x02, seq, distance())
            try:
                with lock:
                    c.sendall(out)
            except OSError:
                pass
        seq += 1
        time.sleep(0.2)


def greet(c):
    """WebSocket 握手；不是 WebSocket 就關掉並回 False。"""
    head = b""
    while b"\r\n\r\n" not in head:
        part = c.recv(4096)
        if not part:
            return False
        head += part
    key = re.search(rb"(?i)sec-websocket-key: *(\S+)", head)
    if not key:
        c.close()
        return False
    accept = base64.b64encode(hashlib.sha1(key[1] + b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest())
    c.sendall(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + b"\r\n\r\n")
    return True


def film(c):
    """影像：每秒 10 張，沒有照片時不送。"""
    if not greet(c):
        return
    n = 0
    viewers.append(c)
    try:
        while not off() and c in viewers:
            if picture and glove["cam"] and not scene:
                n += 1
                c.sendall(frame(struct.pack("<HI", n & 0xFFFF, int((time.monotonic() - start) * 1000)) + picture))
                shots.append(time.monotonic())
            time.sleep(0.1)
    except OSError:
        pass
    if c in viewers:
        viewers.remove(c)
    c.close()


def load_scene(path):
    """讀融合資料集（meta.json、events.jsonl、rgb/），回傳 [(秒, 種類, 內容)]。"""
    out = []
    with open(os.path.join(path, "events.jsonl"), encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            o = json.loads(line)
            if o["k"] == "rgb":
                data = open(os.path.join(path, o["file"]), "rb").read()
            elif o["k"] == "tof":
                data = struct.pack("<64H", *o["d"])
            else:
                data = struct.pack("<768h", *o["c100"])
            out.append((float(o["t"]), o["k"], data))
    if not out:
        raise ValueError("資料集是空的")
    return sorted(out, key=lambda e: e[0])


def play():
    """重播 scene：照錄下來的時間間隔送出，播完隔 0.1 秒從頭再來。和 beat、film 一樣看手套的狀態決定送不送。"""
    n = 0
    while True:
        events = scene
        if not events:
            time.sleep(0.2)
            continue
        began = time.monotonic()
        for t, kind, data in events:
            wait = began + t - events[0][0] - time.monotonic()
            if wait > 0:
                time.sleep(wait)
            if scene is not events:              # 換了資料集或停止重播
                break
            g, up = glove, int((time.monotonic() - start) * 1000)
            if off() or g["silent"]:
                continue
            if kind == "rgb":
                n += 1
                if g["cam"]:
                    for c in list(viewers):
                        try:
                            c.sendall(frame(struct.pack("<HI", n & 0xFFFF, up) + data))
                            shots.append(time.monotonic())
                        except OSError:
                            if c in viewers:
                                viewers.remove(c)   # film 會把它關掉
                continue
            c = phone
            if c and g["sensor"] and streaming(kind):
                try:
                    with lock:
                        c.sendall(message(0x03 if kind == "thermal" else 0x02, n, data))
                except OSError:
                    pass
        time.sleep(0.1)


def serve(c):
    global phone
    if not greet(c):
        return
    glove["streams"] = 0                         # 斷線後要重新要求熱像
    old, phone = phone, c
    if old:                                      # 和韌體一樣，新連線取代舊連線
        hang_up(old)
    print("App 已連線", flush=True)
    f = c.makefile("rb")
    try:
        while len(h := f.read(2)) == 2:
            n = h[1] & 127
            if n == 126:
                n = struct.unpack(">H", f.read(2))[0]
            mask, data = f.read(4), f.read(n)
            m = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
            if h[0] & 15 == 8:
                break
            if h[0] & 15 == 2 and len(m) >= 5 and m[0] == 0x23:
                ignored = glove["deaf"] > 0 or not running() or not glove["sensor"]
                glove["deaf"] = max(0, glove["deaf"] - 1)
                if not ignored:
                    glove["mode"] = m[4] & 7
                print(f"收到功能開關 {m[4]:03b}{'（忽略）' if ignored else ''}", flush=True)
            elif h[0] & 15 == 2 and len(m) >= 13 and m[0] == 0x20:
                p = m[4:]
                sure = [p[9 + 6 * i] for i in range(p[8]) if p[10 + 6 * i] >= params[7]]
                if stale():
                    results["votes"] = [0, 0, 0]
                results.update(count=results["count"] + 1, at=time.monotonic(), last=p, votes=results["votes"][1:] + [sure[0] if sure else 0])
            elif h[0] & 15 == 2 and len(m) >= 5 and glove["sensor"]:
                if m[0] == 0x25:
                    glove["streams"] = m[4] & 3
                elif m[0] == 0x21 and glove["deaf"] > 0:
                    glove["deaf"] -= 1
                else:
                    for kind, payload in answer(m, c):
                        with lock:
                            c.sendall(message(kind, 0, payload))
    except OSError:
        pass
    if phone is c:
        phone = None
    c.close()
    print("App 已離線", flush=True)


def hang_up(c):
    try:
        c.shutdown(socket.SHUT_RDWR)
    except OSError:
        pass


def command(line):
    global picture, scene
    name, _, value = line.strip().partition(" ")
    if name == "scene":
        try:
            scene = load_scene(value.strip()) if value.strip() else None
        except (OSError, ValueError, KeyError, struct.error) as e:
            return str(e)
        return f"好，{len(scene)} 筆" if scene else "好"
    if name == "img":
        try:
            picture = open(value, "rb").read() if value else b""
        except OSError as e:
            return str(e)
        return "好"
    if name == "seen":
        p = results["last"]
        ms = struct.unpack_from("<H", p, 2)[0] if p else 0
        return f"{results['count']} 筆，{ms} ms，" + "、".join(f"{p[9 + 6 * i]}:{p[10 + 6 * i] / 255:.2f}" for i in range(p[8] if p else 0))
    if name == "show":
        return str(glove)
    if name == "drop":
        if phone:
            hang_up(phone)
        return "好"
    if name not in glove or not value:
        return HELP
    try:
        v = int(value, 0)
    except ValueError:
        return "數值不對"
    lo, hi = LIMITS.get(name, (0, 255))
    if not lo <= v <= hi:
        return f"數值不對，範圍是 {lo} 到 {hi}"
    glove[name] = v
    if name == "down" and v and phone:           # 馬上切斷，緊接著 down 0 也算關過機；低電量由 beat 切斷
        hang_up(phone)
    return "好"


def accept(srv, handle):
    while True:
        c, _ = srv.accept()
        if off():
            c.close()
        else:
            threading.Thread(target=handle, args=(c,), daemon=True).start()


def main():
    a = argparse.ArgumentParser(description="假手套")
    a.add_argument("--host", default="127.0.0.1", help="要讓實體手機連進來時用 0.0.0.0")
    a.add_argument("--port", type=int, default=81)
    a.add_argument("--cmd", type=int, help="改從這個本機埠收指令")
    a.add_argument("--scene", help="重播這個融合資料集（資料夾）")
    a = a.parse_args()
    if a.scene:
        print(command("scene " + a.scene), flush=True)
    threading.Thread(target=accept, args=(socket.create_server((a.host, a.port)), serve), daemon=True).start()
    threading.Thread(target=accept, args=(socket.create_server((a.host, a.port + 1)), film), daemon=True).start()
    threading.Thread(target=beat, daemon=True).start()
    threading.Thread(target=play, daemon=True).start()
    print(f"假手套在 {a.host}:{a.port}。\n{HELP}", flush=True)
    if a.cmd:
        srv = socket.create_server(("127.0.0.1", a.cmd))
        while True:
            c, _ = srv.accept()
            with c:
                c.sendall(command(c.recv(200).decode()).encode())
    while True:
        try:
            print(command(input("> ")))
        except (EOFError, KeyboardInterrupt):
            return


if __name__ == "__main__":
    main()
