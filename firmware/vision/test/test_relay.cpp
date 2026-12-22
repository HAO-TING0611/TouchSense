// 電腦上跑的測試：不需要開發板。執行 test\run.cmd。
// 後半段把這裡的轉送核心和手套的判斷核心（../../sensor）接在一起，走完「手機 → XIAO → 手套」整條線。
#include <stdio.h>
#include <stdlib.h>
#include <string>
#include <vector>
#include "../../sensor/src/core/glove.h"
#include "../src/core/relay.h"
#include "../src/hal/page.h"
using namespace ts;
typedef std::vector<uint8_t> Bytes;

static int failures = 0, checks = 0;
#define CHECK(c) do { checks++; if (!(c)) { failures++; printf("  失敗 %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)

static std::string vectorDir;
static Bytes load(const std::string& name) {
  Bytes v;
  FILE* f = fopen((vectorDir + "/" + name).c_str(), "rb");
  if (!f) { printf("  找不到測試向量 %s/%s\n", vectorDir.c_str(), name.c_str()); failures++; return v; }
  for (int c; (c = fgetc(f)) != EOF;) v.push_back((uint8_t)c);
  fclose(f);
  return v;
}
static Bytes ws(const Bytes& uart) { return Bytes(uart.begin() + 2, uart.end() - 2); }   // 去掉 SOF 與 CRC

static const uint8_t FW[3] = {1, 2, 3};
struct Rig : RelayIo {
  std::vector<Bytes> sensor, phone;
  Relay r{*this, FW};
  void toSensor(const uint8_t* d, size_t n) override { sensor.push_back(Bytes(d, d + n)); }
  void toPhone(const uint8_t* d, size_t n) override { phone.push_back(Bytes(d, d + n)); }
};

static void sensor_packets_reach_the_phone_unchanged() {
  uint32_t t = 0;
  for (const char* n : {"01_status", "02_tof_frame", "03_thermal_frame", "04_imu_batch", "05_event", "06_param_value", "07_log", "08_test_result"}) {
    Bytes v = load(std::string(n) + ".uart.bin");
    for (size_t chunk : {(size_t)1, (size_t)100, v.size()}) {
      Rig k;
      for (size_t i = 0; i < v.size(); i += chunk) k.r.onUart(t, &v[i], std::min(chunk, v.size() - i));
      CHECK(k.phone.size() == 1 && k.phone[0] == ws(v) && k.sensor.empty());
    }
  }
  Rig k; Bytes hb = load("40_heartbeat_sensor.uart.bin");
  k.r.onUart(0, hb.data(), hb.size());
  CHECK(k.phone.empty() && k.r.sensorAlive(2000) && !k.r.sensorAlive(2001));
}

static void phone_messages_reach_the_sensor_with_crc() {
  for (const char* n : {"20_vision_result", "20_vision_result_empty", "21_param_set", "22_param_get", "23_mode_set", "24_haptic_test", "25_stream_ctrl", "26_test_run"}) {
    Bytes v = load(std::string(n) + ".uart.bin"), m = ws(v);
    Rig k; k.r.onPhone(m.data(), m.size());
    CHECK(k.sensor.size() == 1 && k.sensor[0] == v && k.phone.empty());
  }
  Rig k;
  Bytes bad = ws(load("21_param_set.uart.bin"));
  k.r.onPhone(bad.data(), bad.size() - 1);                       // len 與訊息長度不符
  k.r.onPhone(bad.data(), 3); k.r.onPhone(bad.data(), 0);
  Bytes big(4 + 65); big[0] = 0x30; big[2] = 65; k.r.onPhone(big.data(), big.size());
  bad[0] = 0x41; k.r.onPhone(bad.data(), bad.size());            // 鄰居訊息不轉送
  CHECK(k.sensor.empty());
}

static void camera_settings_are_checked() {
  Rig k; CamConfig c;
  CHECK(!k.r.takeCamConfig(&c));
  Bytes m = {0x42, 0, 4, 0, 2, 1, 99, 0};
  k.r.onPhone(m.data(), m.size());
  CHECK(k.sensor.empty() && k.r.takeCamConfig(&c) && c.resolution == 2 && c.quality == 4 && c.fps == 30);
  CHECK(!k.r.takeCamConfig(&c));
  m[4] = 3; k.r.onPhone(m.data(), m.size()); CHECK(!k.r.takeCamConfig(&c));
}

static void heartbeat_goes_both_ways_at_5_hz() {
  Rig k;
  k.r.state.phoneCtrl = k.r.state.camOk = true; k.r.state.fps = 9; k.r.state.rssi = -50;
  for (uint32_t t = 0; t < 10000; t++) k.r.tick(t);
  CHECK(k.sensor.size() == 50 && k.phone.size() == 50);
  Bytes& b = k.sensor[49];
  CHECK(b.size() == 26 && b[2] == T_HB_XIAO && b[3] == 49 && ws(b) == k.phone[49]);
  CHECK(crc16(&b[2], 22) == get16(&b[24]));
  const uint8_t* p = &b[6];
  CHECK(p[0] == 1 && p[1] == (XF_PHONE_CTRL | XF_CAM_OK) && p[2] == 9 && (int8_t)p[3] == -50 && get32(p + 4) == 9800);
  CHECK(p[12] == 1 && p[13] == 12 && p[14] == 10 && p[15] == 1 && p[16] == 2 && p[17] == 3);
  Bytes hb(12), pl = {2, 0, 255, 0};
  encodePacket(hb.data(), T_HB_SENSOR, 0, pl.data(), 4);
  k.r.onUart(10000, hb.data(), hb.size()); k.r.tick(10000);
  CHECK(k.sensor.back()[7] & XF_PROTO_MISMATCH);
}

static void noise_and_lost_packets() {
  Rig k;
  srand(1);
  for (int i = 0; i < 200000; i++) { uint8_t b = (uint8_t)rand(); k.r.onUart(i / 46, &b, 1); }
  Bytes v = load("03_thermal_frame.uart.bin");
  uint32_t t = 200000 / 46 + 100;
  k.r.tick(t);
  size_t before = k.phone.size();
  k.r.onUart(t, v.data(), v.size());
  CHECK(k.phone.size() == before + 1);
  Rig s; Bytes p(9); uint8_t one = 1;
  for (uint8_t q : {0, 1, 4}) { encodePacket(p.data(), 0x05, q, &one, 1); s.r.onUart(10, p.data(), p.size()); }
  CHECK(s.r.seqLost() == 2);
}

static void websocket_and_jpeg_helpers() {
  uint8_t h[10];
  CHECK(wsBinaryHeader(h, 125) == 2 && h[0] == 0x82 && h[1] == 125);
  CHECK(wsBinaryHeader(h, 126) == 4 && h[1] == 126 && h[2] == 0 && h[3] == 126);
  CHECK(wsBinaryHeader(h, 65535) == 4 && h[2] == 0xFF && h[3] == 0xFF);
  CHECK(wsBinaryHeader(h, 65536) == 10 && h[1] == 127 && h[6] == 0 && h[7] == 1 && h[8] == 0 && h[9] == 0);
  uint8_t j[] = {0xFF, 0xD8, 1, 2, 0xFF, 0xD9, 0, 0};
  CHECK(jpegLength(j, 8) == 6 && jpegLength(j, 5) == 0 && jpegLength(j + 1, 7) == 0 && jpegLength(j, 0) == 0);
}

// ------------------------------------------------------------------ 整條線：手機 ↔ 轉送核心 ↔ 手套核心
struct Line : RelayIo {
  uint32_t t = 0;
  Relay r{*this, FW};
  Glove g{&Line::gloveSend, this};
  bool cut = false;                              // UART 線斷掉
  std::vector<Bytes> phone;
  uint8_t seq = 0;
  uint16_t dist = 600;
  uint8_t seen = HAZ_NONE;
  bool recognizing = false;

  static void gloveSend(void* self, const uint8_t* d, size_t n) { Line* l = (Line*)self; if (!l->cut) l->r.onUart(l->t, d, n); }
  void toSensor(const uint8_t* d, size_t n) override { if (!cut) g.onUart(t, d, n); }
  void toPhone(const uint8_t* d, size_t n) override { phone.push_back(Bytes(d, d + n)); }
  void fromPhone(uint8_t type, Bytes p) {
    Bytes m = {type, seq++, (uint8_t)p.size(), 0};
    m.insert(m.end(), p.begin(), p.end());
    r.onPhone(m.data(), m.size());
  }
  void run(uint32_t ms) {
    for (uint32_t end = t + ms; t < end;) {
      t += 5;
      if (t % 65 == 0) { uint16_t mm[64]; for (auto& m : mm) m = dist; g.onTof(t, mm); }
      if (t % 125 == 0) { static int16_t c[768]; for (auto& x : c) x = 2200; g.onThermal(t, c); }
      if (recognizing && t % 100 == 0) {
        Bytes p(seen ? 15 : 9);
        if (seen) { p[8] = 1; p[9] = seen; p[10] = 230; }
        fromPhone(T_VISION_RESULT, p);
      }
      r.tick(t);
      g.tick(t);
    }
  }
  const Bytes* last(uint8_t type) { for (size_t i = phone.size(); i--;) if (phone[i][0] == type) return &phone[i]; return nullptr; }
};

static void phone_result_makes_the_glove_warn() {
  Line l; l.g.sensorsReady(0);
  l.run(8000); CHECK(!l.g.connected());                          // 只有 XIAO、沒有手機
  l.r.state.phoneCtrl = true; l.recognizing = true; l.run(1500);   // 手套要連續收到 1 秒才採用
  CHECK(l.g.connected() && l.g.visionOk() && !l.g.alerts());
  l.seen = HAZ_BLADE; l.run(1000); CHECK(!l.g.alerts());         // 看到刀，但還很遠
  l.dist = 100; l.run(1000); CHECK(l.g.alerts() == 1 << ALERT_SHARP);
  const Bytes* s = l.last(T_STATUS);
  CHECK(s && (*s)[4] == PROTO_VERSION && l.t - get32(&(*s)[4 + 16]) <= 205);
  l.recognizing = false; l.run(600); CHECK(!l.g.visionOk());     // 辨識停掉，500 ms 後不採用
  l.recognizing = true; l.run(1500); CHECK(l.g.visionOk());
  l.fromPhone(T_MODE_SET, {FEAT_THERMAL | FEAT_GRASP}); l.run(300);
  CHECK(!(l.g.alerts() & 1 << ALERT_SHARP) && (*l.last(T_STATUS))[4 + 2] == (FEAT_THERMAL | FEAT_GRASP));
  l.fromPhone(T_STREAM_CTRL, {STREAM_TOF | STREAM_THERMAL}); l.phone.clear(); l.run(1000);
  CHECK(l.last(T_TOF_FRAME) && l.last(T_THERMAL_FRAME) && l.last(T_THERMAL_FRAME)->size() == 1540);
  CHECK(l.r.crcErrors() == 0 && l.r.seqLost() == 0);
  l.cut = true; l.run(1200);
  CHECK(!l.g.connected() && (l.g.errors() & ERR_XIAO_LINK));     // 線斷了，手套轉成獨立模式
  l.run(1000); CHECK(!l.r.sensorAlive(l.t));
}

static void phone_can_run_a_motor_test_and_read_the_result() {
  Line l; l.g.sensorsReady(0); l.r.state.phoneCtrl = l.recognizing = true; l.run(3000);
  l.fromPhone(T_TEST_RUN, {TI_MOTOR, 3, 160, 0, 0xF4, 0x01}); l.run(100);
  const Bytes* m = l.last(T_TEST_RESULT);
  CHECK(m && (*m)[4] == TI_MOTOR && (*m)[5] == TV_RUNNING && (*m)[6] == 160 && (*m)[7] == 3);
  l.run(600); m = l.last(T_TEST_RESULT);
  CHECK((*m)[5] == TV_CHECK && m->size() > 8);
  l.g.testResult(l.t, TI_WIRES, TV_FAIL, 0x0103, std::string(400, 'x').c_str());   // 最長的一則也要送得到
  m = l.last(T_TEST_RESULT); CHECK(m->size() == 4 + 4 + 180 && (*m)[2] == 184 && get16(&(*m)[6]) == 0x0103);
}

static void embedded_test_page_is_up_to_date() {      // 改了 web/test.html 卻忘記執行 web/build.py
  std::string html;
  if (FILE* f = fopen("../web/test.html", "rb")) {
    for (int c; (c = fgetc(f)) != EOF;) if (c != '\r') html += (char)c;
    fclose(f);
  }
  CHECK(html.size() > 1000 && html == TEST_PAGE);
}

int main(int argc, char** argv) {
  vectorDir = argc > 1 ? argv[1] : "../../../../ESP_AP_Guider/protocol/vectors";
#define T(f) {#f, f}
  struct { const char* name; void (*f)(); } all[] = {T(sensor_packets_reach_the_phone_unchanged), T(phone_messages_reach_the_sensor_with_crc),
    T(camera_settings_are_checked), T(heartbeat_goes_both_ways_at_5_hz), T(noise_and_lost_packets), T(websocket_and_jpeg_helpers),
    T(phone_result_makes_the_glove_warn), T(phone_can_run_a_motor_test_and_read_the_result), T(embedded_test_page_is_up_to_date)};
  int bad = 0;
  for (auto& t : all) {
    int f = failures;
    t.f();
    printf("%s %s\n", failures == f ? "通過" : "失敗", t.name);
    bad += failures != f;
  }
  printf("%d 項測試，%d 項失敗（%d 次檢查）\n", (int)(sizeof(all) / sizeof(*all)), bad, checks);
  return bad != 0;
}
