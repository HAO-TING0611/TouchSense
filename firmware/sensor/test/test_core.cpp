// 電腦上跑的測試：不需要開發板。執行 test\run.cmd。
#include <math.h>
#include "harness.h"
#include "../src/core/glove.h"
using namespace ts;

// ------------------------------------------------------------------ 模擬：每 5 ms 一步，餵感測資料與心跳
struct Msg { uint32_t t; uint8_t type, seq; std::vector<uint8_t> p; };
struct Played { uint32_t t; uint8_t pattern, detail, prio; };

struct Sim {
  uint32_t t = 0;
  // 世界的狀態
  uint16_t dist = 600; int col = 3;              // 0 = 前方沒有東西
  const uint16_t* view = nullptr;                // 有設定時，距離整張用這一張
  int16_t hot = 2500, cold = 2000; int hotCol = 5;
  bool tof = true, thermal = true, xiao = false, phone = false, vision = false;
  uint8_t cls = HAZ_NONE, conf = 230;
  std::vector<Msg> sent;
  std::vector<Played> played;
  Output out = {};
  uint8_t seqP = 0, seqX = 0;
  uint32_t lastPhrase = 0, lastOn = 0, minSilence = 100000;
  uint16_t lastKey = 0;
  Glove g{&Sim::onSend, this};

  static void onSend(void* s, const uint8_t* d, size_t n) {
    Sim* self = (Sim*)s;
    CHECK(d[0] == 0xAA && d[1] == 0x55 && n == (size_t)get16(d + 4) + 8 && crc16(d + 2, n - 4) == get16(d + n - 2));
    self->sent.push_back({self->t, d[2], d[3], std::vector<uint8_t>(d + 6, d + n - 2)});
  }
  void uart(uint8_t type, uint8_t seq, std::vector<uint8_t> p) {
    uint8_t b[128];
    g.onUart(t, b, encodePacket(b, type, seq, p.data(), p.size()));
  }
  void fromPhone(uint8_t type, std::vector<uint8_t> p) { uart(type, seqP++, p); }
  void setParam(uint8_t id, int32_t v) { std::vector<uint8_t> p(8); p[0] = id; put32(&p[4], (uint32_t)v); fromPhone(T_PARAM_SET, p); }

  void step() {
    t += 5;
    if (tof && t % 65 == 0) {
      uint16_t mm[64];
      for (int i = 0; i < 64; i++) mm[i] = view ? view[i] : dist && i % 8 == col ? dist : 0;
      g.onTof(t, mm);
    }
    if (thermal && t % 125 == 0) {
      static int16_t c[768];
      for (int i = 0; i < 768; i++) c[i] = 2200;
      c[hotCol] = c[hotCol + 1] = hot; c[700] = c[701] = cold;
      g.onThermal(t, c);
    }
    if (xiao && t % 200 == 0) {
      std::vector<uint8_t> p(18);
      p[0] = PROTO_VERSION; p[1] = (uint8_t)(XF_CAM_OK | XF_SENSOR_ALIVE | (phone ? XF_PHONE_CTRL : 0)); put32(&p[4], t);
      uart(T_HB_XIAO, seqX++, p);
    }
    if (xiao && phone && vision && t % 100 == 0) {
      std::vector<uint8_t> p(cls ? 15 : 9);
      put16(&p[0], (uint16_t)(t / 100));
      if (cls) { p[8] = 1; p[9] = cls; p[10] = conf; p[11] = p[12] = 128; p[13] = p[14] = 40; }
      fromPhone(T_VISION_RESULT, p);
    }
    out = g.tick(t);
    const Phrase& c = g.arbiter().current();
    if (g.arbiter().started() != lastPhrase) {
      lastPhrase = g.arbiter().started();
      played.push_back({t, c.pattern, c.detail, c.prio});
      uint16_t key = (uint16_t)(c.pattern << 8 | c.detail);
      if (lastOn && key != lastKey && t - lastOn < minSilence) minSilence = t - lastOn;
      lastKey = key;
    }
    if (motors()) lastOn = t;
  }
  void run(uint32_t ms) { for (uint32_t end = t + ms; t < end;) step(); }
  uint8_t motors() const { uint8_t m = 0; for (int i = 0; i < 6; i++) if (out.duty[i]) m |= (uint8_t)(1 << i); return m; }
  void boot() { run(100); g.sensorsReady(t); run(3000); }           // 含開機的「視覺不可用」告知
  void connect() { xiao = phone = vision = true; run(2500); }
  int count(uint8_t pattern, uint32_t since, int detail = -1) const {
    int n = 0;
    for (auto& p : played) n += p.t > since && p.pattern == pattern && (detail < 0 || p.detail == detail);
    return n;
  }
  int events(uint8_t id, uint32_t since, int a = -1) const {
    int n = 0;
    for (auto& m : sent) n += m.t > since && m.type == T_EVENT && m.p[4] == id && (a < 0 || m.p[5] == a);
    return n;
  }
  const Msg* last(uint8_t type) const { for (size_t i = sent.size(); i--;) if (sent[i].type == type) return &sent[i]; return nullptr; }
};

// ------------------------------------------------------------------ 協定
TEST(crc_reference_values) {
  CHECK(crc16((const uint8_t*)"123456789", 9) == 0x29B1);
  CHECK(crc16(nullptr, 0) == 0xFFFF);
  uint8_t d[1540];                                 // 查表要和逐位元算的結果相同
  uint16_t slow = 0xFFFF;
  for (size_t i = 0; i < sizeof(d); i++) {
    d[i] = (uint8_t)rand();
    slow ^= (uint16_t)(d[i] << 8);
    for (int b = 0; b < 8; b++) slow = (uint16_t)((slow & 0x8000) ? (slow << 1) ^ 0x1021 : slow << 1);
    CHECK(crc16(d, i + 1) == slow);
  }
  const uint8_t g[] = {0x22, 0x13, 0x01, 0x00, 0xFF};
  CHECK(crc16(g, 5) == 0xF480);
}

TEST(protocol_vectors_encode_identically) {
  const char* names[] = {"01_status", "02_tof_frame", "03_thermal_frame", "04_imu_batch", "05_event", "06_param_value", "07_log", "08_test_result",
    "20_vision_result", "20_vision_result_empty", "21_param_set", "22_param_get", "23_mode_set", "24_haptic_test",
    "25_stream_ctrl", "26_test_run", "40_heartbeat_sensor", "41_heartbeat_xiao", "42_cam_config"};
  for (auto n : names) {
    auto v = load((std::string(n) + ".uart.bin").c_str());
    if (v.size() < 8) { CHECK(false); continue; }
    std::vector<uint8_t> o(v.size() + 8);
    size_t len = encodePacket(o.data(), v[2], v[3], v.data() + 6, v.size() - 8);
    o.resize(len);
    CHECK(o == v);
  }
}

struct Got { std::vector<uint8_t> types; };
static void collect(void* c, const Packet& p) { ((Got*)c)->types.push_back(p.type); }

TEST(parser_resynchronizes) {
  auto v = load("90_resync_stream.uart.bin");
  for (size_t chunk : {(size_t)1, (size_t)7, v.size()}) {
    uint8_t rx[MAX_PAYLOAD_TO_SENSOR + 8]; PacketParser ps(rx, MAX_PAYLOAD_TO_SENSOR);
    Got got;
    for (size_t i = 0; i < v.size(); i += chunk) ps.feed(0, &v[i], std::min(chunk, v.size() - i), collect, &got);
    ps.tick(100, collect, &got);
    CHECK((got.types == std::vector<uint8_t>{T_HB_XIAO, T_VISION_RESULT, T_PARAM_SET}));
  }
  // 宣稱很長的假 SOF 之後接真的封包：20 ms 沒有新資料就放棄假的
  uint8_t b[64] = {0xAA, 0x55, 0x23, 0, 40, 0};
  uint8_t one = 5;
  size_t n = 6 + encodePacket(b + 6, T_MODE_SET, 0, &one, 1);
  uint8_t rx[MAX_PAYLOAD_TO_SENSOR + 8]; PacketParser ps(rx, MAX_PAYLOAD_TO_SENSOR);
  Got got;
  ps.feed(0, b, n, collect, &got);
  CHECK(got.types.empty());
  ps.tick(25, collect, &got);
  CHECK((got.types == std::vector<uint8_t>{T_MODE_SET}));
}

TEST(sequence_gaps_are_counted) {
  SeqCounter s;
  CHECK(s.onSeq(0, 250) == 0);
  CHECK(s.onSeq(10, 251) == 0);
  CHECK(s.onSeq(20, 254) == 2);
  CHECK(s.onSeq(30, 0) == 1);
  CHECK(s.onSeq(40, 0) == 0);
  CHECK(s.onSeq(2000, 50) == 0);
}

TEST(status_and_heartbeat_are_5_hz) {
  Sim s; s.boot();
  size_t a = s.sent.size();
  s.run(1000);
  int st = 0, hb = 0;
  for (size_t i = a; i < s.sent.size(); i++) { st += s.sent[i].type == T_STATUS; hb += s.sent[i].type == T_HB_SENSOR; }
  CHECK(st == 5 && hb == 5);
  const Msg* m = s.last(T_STATUS);
  CHECK(m && m->p.size() == 28 && m->p[0] == 1 && m->p[1] == LC_RUNNING && m->p[2] == FEAT_ALL && m->p[3] == CONN_STANDALONE);
  CHECK(m && get32(&m->p[16]) == m->t && (get32(&m->p[12]) & ERR_XIAO_LINK));
}

TEST(params_follow_the_table) {
  Sim s; s.boot(); s.connect();
  auto reply = [&](uint8_t id, int32_t v) { s.setParam(id, v); auto* m = s.last(T_PARAM_VALUE); return std::make_pair((int)m->p[1], (int32_t)get32(&m->p[4])); };
  CHECK(reply(P_HOT_WARN, 5500) == std::make_pair((int)RES_OK, 5500));
  CHECK(reply(P_HOT_WARN, 6000) == std::make_pair((int)RES_REJECTED, 5500));   // 不可高於強預警
  CHECK(reply(P_DIST_ALERT, 5) == std::make_pair((int)RES_CLAMPED, 50));
  CHECK(Params()[P_MOTOR_MASK] == 0x3A);
  CHECK(reply(P_MOTOR_MASK, 0x3F) == std::make_pair((int)RES_CLAMPED, 0x3A));  // 舊的 6 顆設定：只留有裝的 4 顆。開機載入時走同一個 Params::set
  CHECK(reply(P_MOTOR_MASK, 0x05) == std::make_pair((int)RES_REJECTED, 0x3A)); // 只剩沒裝的 1、3 號，等於全部關掉
  CHECK(reply(P_MOTOR_MASK, 0xC0) == std::make_pair((int)RES_REJECTED, 0x3A)); // 不可全部關掉
  CHECK(reply(0x30, 1) == std::make_pair((int)RES_UNKNOWN_ID, 0));
  s.run(1100);
  CHECK(s.g.paramsToSave(s.t));
  CHECK(!s.g.paramsToSave(s.t));
  size_t a = s.sent.size();
  s.fromPhone(T_PARAM_GET, {PARAM_ALL});
  CHECK(s.sent.size() - a == 11);
}

TEST(streams_only_when_asked) {
  Sim s; s.boot(); s.connect();
  uint32_t t0 = s.t;
  s.fromPhone(T_STREAM_CTRL, {STREAM_TOF | STREAM_THERMAL});
  s.run(2000);
  int tof = 0, th = 0;
  for (auto& m : s.sent) if (m.t > t0) { tof += m.type == T_TOF_FRAME && m.p.size() == 128; th += m.type == T_THERMAL_FRAME && m.p.size() == 1536; }
  CHECK(tof >= 29 && th == 8);
  s.phone = false; s.run(1500);
  CHECK(s.g.streams() == 0);                       // 斷線後要手機重新要求
}

// ------------------------------------------------------------------ 感測判讀
TEST(nav_distance_and_side) {
  for (int col = 0; col < 8; col++) {
    NavFilter f; uint16_t mm[64] = {};
    for (int r = 0; r < 8; r++) mm[r * 8 + col] = 240;
    Nav n; for (int i = 0; i < 3; i++) n = f.update(mm);
    CHECK(n.mm == 240);
    float x = TOF_X_MM + n.mm * tanf((col - 3.5f) * 0.0981748f + TOF_YAW_DEG * 0.0174533f);   // 離手中心幾 mm
    CHECK(n.side == (x < -SIDE_MM ? LEFT : x > SIDE_MM ? RIGHT : MIDDLE));
  }
  NavFilter f; uint16_t far[64], glitch[64];
  for (int i = 0; i < 64; i++) far[i] = glitch[i] = 600;
  glitch[10] = 30;
  f.update(far); f.update(far);
  CHECK(f.update(glitch).mm == 600);               // 單獨一幀的雜訊不算
}

TEST(temperature_ignores_one_bad_pixel) {
  int16_t c[768];
  for (int i = 0; i < 768; i++) c[i] = 2500;
  c[100] = 20000; c[101] = -3000; c[102] = TEMP_INVALID;
  CHECK(readTemp(c).hot == 2500 && readTemp(c).cold == 2500);
  c[32 * 5 + 30] = 7000; c[32 * 6 + 30] = 7000; c[100] = 2500;
  CHECK(readTemp(c).hot == 7000 && readTemp(c).hotSide == RIGHT);
  for (int i = 0; i < 768; i++) c[i] = TEMP_INVALID;
  CHECK(readTemp(c).hot == TEMP_INVALID);
}

TEST(warm_side_is_judged_from_the_middle_of_the_hand) {                      // 熱像裝在拇指側：正前方的東西在畫面偏右
  auto side = [](int x, uint16_t mm, uint16_t told) {                         // x：離手中心幾 mm；mm：真正多遠；told：引導的距離
    int16_t c[768];
    for (auto& v : c) v = 2200;
    int col = (int)lroundf(15.5f + atan2f(x - THERMAL_X_MM, mm) / 0.0174533f / THERMAL_COL_DEG);
    CHECK(col >= 4 && col < 28);
    c[32 * 9 + col] = c[32 * 10 + col] = 4000;
    return readTemp(c, MIDDLE, told).hotSide;
  };
  for (uint16_t mm : {100, 300}) CHECK(side(0, mm, mm) == MIDDLE);
  CHECK(side(-80, 100, 100) == LEFT && side(-100, 300, 300) == LEFT && side(100, 300, 300) == RIGHT && side(90, 200, 200) == RIGHT);
  CHECK(side(0, 300, DIST_NONE) == MIDDLE && side(100, 300, DIST_NONE) == RIGHT);   // 不知道多遠：當作 30 cm
  CHECK(side(36, 100, 40) == RIGHT);                                          // 引導的距離比 10 cm 近：當作 10 cm。照 4 cm 算會變成中間
  Sim s; s.boot(); s.hot = 4000; s.hotCol = 21; s.dist = 100; s.run(1000);
  CHECK(s.g.temp().hotSide == MIDDLE);
  s.dist = 0; s.run(1000); CHECK(s.g.temp().hotSide == RIGHT);                // 沒有目標
  s.dist = 100; s.run(1000); s.tof = false; s.run(1000); CHECK(s.g.temp().hotSide == RIGHT);   // 距離是舊的，不能用
}

TEST(thermal_module_turned_90_degrees_is_shown_upright) {
  int16_t c[768];
  for (int i = 0; i < 768; i++) c[i] = TEMP_INVALID;
  int kept = 0;
  for (int i = 0; i < 768; i++) {
    int at = thermalUpright(i);
    if (at < 0) continue;
    CHECK(at < 768 && c[at] == TEMP_INVALID);           // 每一格最多放一個像素
    c[at] = 2500;
    kept++;
  }
  CHECK(kept == 24 * 24);
  for (int y = 0; y < 24; y++)
    for (int x = 0; x < 32; x++) CHECK((c[y * 32 + x] == TEMP_INVALID) == (x < 4 || x >= 28));
  // 原始順序的第幾列 = 畫面的左右，第幾欄 = 畫面的上下
  CHECK(thermalUpright(0 * 32 + 4) == 0 * 32 + 4);      // 左上
  CHECK(thermalUpright(23 * 32 + 27) == 23 * 32 + 27);  // 右下
  CHECK(thermalUpright(12 * 32 + 3) == -1 && thermalUpright(12 * 32 + 28) == -1);
  c[thermalUpright(20 * 32 + 16)] = c[thermalUpright(20 * 32 + 17)] = 7000;
  CHECK(readTemp(c).hot == 7000 && readTemp(c).hotSide == RIGHT);
  c[thermalUpright(20 * 32 + 16)] = c[thermalUpright(20 * 32 + 17)] = 2500;
  c[thermalUpright(2 * 32 + 16)] = c[thermalUpright(2 * 32 + 17)] = 7000;
  CHECK(readTemp(c).hotSide == LEFT);
}

TEST(window_glare_is_dropped_but_a_near_object_is_kept) {
  const uint16_t real[64] = {                              // 2026-12-23 實錄，前方沒有近的東西
    922, 1237, 1762, 1761, 1768, 1772, 1782, 0,     975, 1341, 1735, 1737, 1736, 1737, 1751, 1723,
    1011, 1629, 1713, 1703, 1708, 1714, 1719, 1735, 503, 1457, 1643, 1648, 561, 529, 517, 1590,
    505, 1392, 1000, 517, 56, 527, 519, 1545,       499, 684, 35, 52, 49, 51, 493, 1297,
    447, 90, 84, 102, 98, 81, 77, 1199,             30, 31, 43, 52, 56, 42, 48, 0};
  uint16_t mm[64];
  memcpy(mm, real, sizeof mm);
  dropWindowGlare(mm);
  uint16_t nearest = 9999;
  for (int i = 0; i < 64; i++) {
    CHECK(mm[i] == 0 || mm[i] == real[i]);
    if (i < 32) CHECK(mm[i] == real[i]);
    if (mm[i] && mm[i] < nearest) nearest = mm[i];
  }
  CHECK(nearest == 447);
  memcpy(mm, real, sizeof mm);
  for (int y = 0; y < 8; y++) for (int x = 3; x < 8; x++) mm[y * 8 + x] = 45;   // 真的有東西貼到 4.5 cm
  uint16_t before[64];
  memcpy(before, mm, sizeof mm);
  dropWindowGlare(mm);
  CHECK(!memcmp(mm, before, sizeof mm));
  for (int i = 0; i < 64; i++) mm[i] = i == 40 ? 150 : 1500;                    // 沒有反光時，下方的近物照樣保留
  dropWindowGlare(mm);
  CHECK(mm[40] == 150);
}

TEST(bottle_on_a_table_is_found_instead_of_the_table) {
  const uint16_t real[64] = {                              // 2026-12-23 實錄（中位數）：瓶子約 23.5 cm 在左邊，後面白板 44 cm，下面是桌面
    440, 387, 237, 254, 428, 441, 443, 447,
    443, 351, 239, 266, 430, 444, 446, 448,
    445, 318, 238, 267, 435, 449, 450, 452,
    449, 322, 234, 271, 436, 451, 454, 457,
    438, 270, 234, 260, 278, 435, 444, 450,
    264, 241, 224, 233, 257, 286, 305, 324,
    190, 182, 183, 188, 188, 189, 199, 209,
    79, 80, 125, 120, 106, 94, 98, 0};
  NavFilter f;
  Nav n;
  for (int k = 0; k < 10; k++) n = f.update(real);
  CHECK(n.mm >= 224 && n.mm <= 245);
  CHECK(n.side == LEFT);
  uint16_t mm[64];
  for (int i = 0; i < 64; i++) mm[i] = 300;                // 正面的平板不是桌面，要保留
  dropTable(mm);
  for (int i = 0; i < 64; i++) CHECK(mm[i] == 300);
  for (int i = 0; i < 64; i++) mm[i] = i >= 48 && i % 8 >= 3 && i % 8 <= 5 ? 90 : 0;   // 從下方伸進來的東西，兩列都看到
  dropTable(mm);
  CHECK(mm[52] == 90 && mm[60] == 90);
}

TEST(side_is_judged_from_the_middle_of_the_hand) {
  const struct { int col, mm; Side side; } T[] = {{3, 200, LEFT}, {5, 200, MIDDLE}, {7, 200, MIDDLE}, {4, 600, MIDDLE}, {7, 600, RIGHT}, {0, 600, LEFT}};
  for (auto& t : T) {
    NavFilter f; Nav n; uint16_t mm[64] = {};
    for (int y = 1; y < 4; y++) mm[y * 8 + t.col] = (uint16_t)t.mm;
    for (int k = 0; k < 5; k++) n = f.update(mm);
    CHECK(n.side == t.side);
  }
}

TEST(wide_things_in_front_are_in_the_middle) {                               // 感測器在拇指側，看到的一段偏左；從 from 到 to 是離手中心幾 mm
  auto side = [](int from, int to, uint16_t away) {
    NavFilter f; Nav n; uint16_t mm[64];
    for (int i = 0; i < 64; i++) {
      float x = TOF_X_MM + away * tanf((i % 8 - 3.5f) * 0.0981748f + TOF_YAW_DEG * 0.0174533f);
      mm[i] = x >= from && x <= to ? away : 1500;
    }
    for (int k = 0; k < 5; k++) n = f.update(mm);
    return n.side;
  };
  for (uint16_t away : {120, 150, 300, 600}) CHECK(side(-2000, 2000, away) == MIDDLE && side(-150, 150, away) == MIDDLE);   // 牆、30 cm 寬的箱子
  for (uint16_t away : {300, 600}) CHECK(side(-350, -50, away) == LEFT && side(50, 350, away) == RIGHT);                    // 箱子往旁邊移 20 cm
  uint16_t bottle[64];                                                       // 左邊的瓶子連著一樣遠的一排桌面：不會變得和桌面一樣寬
  for (int i = 0; i < 64; i++) bottle[i] = i / 8 == 6 ? 390 : i >= 8 && i < 48 && (i % 8 == 1 || i % 8 == 2) ? 380 : 1500;
  CHECK(NavFilter().update(bottle).side == LEFT);
  auto warm = [](int from, int to, uint16_t away) {
    int16_t c[768];
    for (int i = 0; i < 768; i++) {
      float x = THERMAL_X_MM + away * tanf((i % 32 - 15.5f) * THERMAL_COL_DEG * 0.0174533f);
      c[i] = i % 32 < 4 || i % 32 >= 28 ? TEMP_INVALID : x >= from && x <= to ? 6000 : 2200;
    }
    return readTemp(c, MIDDLE, away).hotSide;
  };
  for (uint16_t away : {100, 200}) CHECK(warm(-140, 140, away) == MIDDLE);    // 28 cm 的鍋子
  CHECK(warm(-340, -60, 200) == LEFT && warm(60, 340, 300) == RIGHT);
  CHECK(warm(2000, 2000, 300) == MIDDLE);                                    // 到處一樣熱
}

TEST(slightly_oblique_wall_is_in_the_middle) {
  const uint16_t real[64] = {                              // 2026-12-24 實錄的一幀：只有牆和桌面。最近的格子集中在左邊
    344, 347, 349, 354, 357, 359, 365, 369,
    351, 352, 356, 362, 364, 367, 375, 375,
    355, 359, 366, 369, 369, 376, 378, 382,
    359, 362, 371, 369, 375, 381, 386, 390,
    275, 295, 311, 302, 314, 331, 351, 356,
    182, 190, 209, 206, 214, 220, 227, 248,
    0, 0, 0, 150, 153, 161, 167, 173,
    0, 0, 0, 117, 130, 109, 107, 0};
  NavFilter f;
  Nav n;
  for (int k = 0; k < 10; k++) n = f.update(real);
  CHECK(n.mm == 344 && n.side == MIDDLE);
}

TEST(stray_warm_pixels_do_not_make_a_mug_wide) {
  auto side = [](int rows, int from, int to, int strays, int col, uint16_t mm) {   // 第 from–to 欄的杯子，第 col 欄另外有幾個一樣熱的像素
    int16_t t[768];
    for (int i = 0; i < 768; i++) t[i] = i / 32 >= 8 && i / 32 < 8 + rows && i % 32 >= from && i % 32 <= to ? 6000 : 2200;
    for (int k = 0; k < strays; k++) t[(12 + k) * 32 + col] = 6000;
    return readTemp(t, MIDDLE, mm).hotSide;
  };
  for (int n : {0, 1, 4}) CHECK(side(8, 6, 12, n, 26, 300) == LEFT && side(8, 22, 27, n, 5, 300) == RIGHT);
  for (int n : {0, 1, 2}) CHECK(side(4, 9, 10, n, 26, 500) == LEFT && side(4, 24, 25, n, 5, 500) == RIGHT);   // 遠的杯子只有 8 個像素
}

TEST(wall_right_behind_the_bottle_does_not_pull_the_side) {
  const uint16_t real[64] = {                              // 2026-12-24 實錄（中位數）：瓶子約 34 cm、在中間，牆在它後面約 2 cm
    354, 355, 359, 363, 365, 337, 363, 379,
    360, 362, 366, 372, 369, 345, 375, 383,
    365, 369, 374, 378, 358, 339, 383, 392,
    367, 370, 375, 379, 368, 351, 390, 398,
    297, 309, 314, 318, 314, 322, 358, 375,
    193, 203, 214, 219, 221, 238, 254, 270,
    147, 149, 152, 158, 163, 169, 177, 184,
    63, 92, 107, 125, 139, 120, 0, 0};
  NavFilter f;
  Nav n;
  for (int k = 0; k < 10; k++) n = f.update(real);
  CHECK(n.mm >= 327 && n.mm <= 347);
  CHECK(n.side == MIDDLE);
}

TEST(bottle_on_the_right_wins_over_the_edge_of_the_table) {
  const uint16_t real[64] = {                              // 2026-12-24 實錄（中位數）：瓶子約 29 cm 在右邊，只有最右欄看得到；下半部是桌面和牆混出來的讀值
    357, 359, 363, 367, 372, 375, 378, 286,
    359, 360, 365, 371, 374, 379, 381, 295,
    360, 364, 369, 373, 377, 381, 383, 300,
    362, 366, 372, 375, 378, 384, 385, 306,
    363, 365, 292, 299, 375, 381, 385, 300,
    332, 259, 262, 235, 268, 276, 351, 285,
    263, 250, 249, 255, 261, 266, 270, 259,
    168, 157, 159, 182, 190, 185, 194, 0};
  NavFilter f;
  Nav n;
  for (int k = 0; k < 10; k++) n = f.update(real);
  CHECK(n.mm >= 276 && n.mm <= 306);
  CHECK(n.side == RIGHT);
  uint16_t mm[64];                                         // 下方很近的東西仍然要算
  for (int i = 0; i < 64; i++) mm[i] = i >= 48 && i % 8 >= 3 && i % 8 <= 5 ? 90 : 400;
  NavFilter g;
  for (int k = 0; k < 10; k++) n = g.update(mm);
  CHECK(n.mm == 90);
}

// ------------------------------------------------------------------ 警示
TEST(hot_alert_threshold_hysteresis_and_latency) {
  Sim s; s.boot();
  s.hot = 4999; s.run(1000); CHECK(!s.g.alerts());
  s.hot = 5000; uint32_t t0 = s.t;
  while (!s.count(PAT_DANGER, t0, ALERT_HOT_WARN) && s.t < t0 + 1000) s.step();
  CHECK(s.t - t0 <= 300);
  s.hot = 4800; s.run(3000); CHECK(s.g.alerts() == 1 << ALERT_HOT_WARN);   // 還沒退 3 °C
  s.hot = 6200; s.run(3000); CHECK(s.g.alerts() == 1 << ALERT_HOT_STRONG);
  s.hot = 5800; s.run(500);  CHECK(s.g.alerts() == 1 << ALERT_HOT_STRONG);
  s.hot = 5600; s.run(500);  CHECK(s.g.alerts() == 1 << ALERT_HOT_WARN);
  t0 = s.t; s.hot = 4600; s.run(4000);
  CHECK(!s.g.alerts() && s.count(PAT_ALERT_CLEARED, t0) == 1);
  s.cold = 400; s.run(500); CHECK(s.g.alerts() == 1 << ALERT_COLD);
  CHECK(above(true, 5000, 5000, 0) && below(true, 150, 150, 0));             // 遲滯設成 0 時，剛好在門檻上不能一直開關
}

TEST(sharp_alert_needs_vision_and_distance) {
  Sim s; s.boot(); s.connect();
  s.cls = HAZ_BLADE; s.dist = 400; s.run(1000); CHECK(!s.g.alerts());        // 看到了但還遠
  s.dist = 140; uint32_t t0 = s.t;
  while (!s.count(PAT_DANGER, t0) && s.t < t0 + 1000) s.step();
  CHECK(s.g.alerts() == 1 << ALERT_SHARP && s.t - t0 <= 300);
  s.cls = HAZ_NONE; s.run(150); CHECK(s.g.alerts());                         // 漏抓一兩幀不會關掉
  t0 = s.t; s.run(3500); CHECK(!s.g.alerts() && s.count(PAT_ALERT_CLEARED, t0) == 1);
  s.cls = HAZ_BLADE; s.conf = 100; s.run(1000); CHECK(!s.g.alerts());        // 信心值不足
  Sim q; q.boot(); q.dist = 100; q.run(2000); CHECK(!q.g.alerts());          // 沒有手機
}

TEST(sharp_alert_within_200ms_once_near) {
  Sim s; s.boot(); s.connect();
  s.dist = 120; s.run(1000); uint32_t t0 = s.t;
  s.cls = HAZ_POINT;
  while (!s.g.alerts() && s.t < t0 + 1000) s.step();
  CHECK(s.t - t0 <= 200);
}

// 手往下斜 30° 看桌面的距離圖，h = 感測頭離桌面幾 mm。薄的東西平放在桌上，讀到的就是桌面的距離
static void tableView(uint16_t mm[64], float h) {
  for (int i = 0; i < 64; i++) mm[i] = (uint16_t)(h / (tanf((i / 8 - 3.5f) * 0.0981748f) * 0.8660f + 0.5f));
}

TEST(sharp_thing_flat_on_a_table_warns_although_the_table_is_hidden) {
  uint16_t far[64], near[64];
  tableView(far, 200); tableView(near, 105);
  Sim s; s.boot(); s.connect(); s.cls = HAZ_BLADE;
  s.view = far; s.run(1500); CHECK(!s.g.alerts() && s.g.nav().anyMm > 200);   // 最近的桌面還在 24 cm 外
  s.view = near; s.run(65); s.view = far; s.run(300); CHECK(!s.events(EVT_ALERT_ON, 0));   // 單獨一幀的雜訊不算
  s.view = near; uint32_t t0 = s.t; s.run(1500);
  CHECK(s.g.nav().mm == DIST_NONE && s.g.nav().anyMm <= 150);                 // 引導照樣看不到桌面
  CHECK(s.g.alerts() == 1 << ALERT_SHARP && s.count(PAT_DANGER, t0) > 0 && s.count(PAT_NAV, t0) == 0);
  CHECK(s.events(EVT_ALERT_ON, t0) == 1);
  for (auto& m : s.sent) if (m.t > t0 && m.type == T_EVENT && m.p[4] == EVT_ALERT_ON) CHECK(get16(&m.p[10]) == s.g.nav().anyMm);
  s.cls = HAZ_NONE; s.run(2000); CHECK(!s.g.alerts());                        // 只有桌面、沒看到尖銳物：不警示
}

TEST(window_edge_does_not_make_a_far_sharp_thing_near) {
  const uint16_t real[64] = {                              // 2026-12-24 實錄（中位數）：瓶子約 28 cm，下面的桌面約 17 cm。最下面一列的 65–143 是窗口邊緣，上一列沒有看到
    401, 395, 391, 387, 385, 382, 380, 379,
    405, 399, 396, 394, 391, 388, 385, 382,
    407, 403, 402, 399, 396, 394, 391, 387,
    412, 407, 406, 402, 399, 397, 395, 392,
    395, 389, 281, 285, 290, 384, 388, 387,
    260, 265, 280, 278, 264, 295, 301, 307,
    176, 0, 169, 193, 198, 201, 206, 211,
    65, 0, 64, 98, 122, 86, 143, 0};
  Sim s; s.boot(); s.connect(); s.cls = HAZ_SCISSORS;
  s.view = real; s.run(2000);
  CHECK(!s.g.alerts() && s.g.nav().anyMm == 169);
}

TEST(every_feature_combination) {
  for (uint8_t f = 0; f <= FEAT_ALL; f++) {
    Sim s; s.boot(); s.connect();
    s.fromPhone(T_MODE_SET, {f});
    s.run(1500);
    CHECK(s.g.features() == f);
    uint32_t t0 = s.t;
    s.dist = 250; s.hot = 4000; s.run(2000);                                 // 安全範圍：只該有常態回饋
    CHECK((s.count(PAT_NAV, t0) > 0) == !!(f & FEAT_GRASP));
    CHECK((s.count(PAT_TEMP, t0) > 0) == ((f & FEAT_THERMAL) && !(f & FEAT_GRASP)));
    CHECK(s.g.alerts() == 0);
    t0 = s.t;
    s.dist = 120; s.hot = 5500; s.cls = HAZ_SHARD; s.run(6000);              // 兩種危險同時出現
    CHECK((s.count(PAT_DANGER, t0, ALERT_SHARP) > 0) == !!(f & FEAT_SHARP));
    CHECK((s.count(PAT_DANGER, t0, ALERT_HOT_WARN) > 0) == !!(f & FEAT_THERMAL));
    if (!f) CHECK(!s.motors());
  }
}

TEST(feature_change_is_confirmed) {
  Sim s; s.boot(); s.connect();
  uint32_t t0 = s.t;
  s.fromPhone(T_MODE_SET, {FEAT_GRASP}); s.run(1500);
  CHECK(s.count(PAT_MODE_CONFIRM, t0, N_MODE_OFF) == 1 && s.events(EVT_MODE_CHANGED, t0 - 1) == 1);
  t0 = s.t;
  s.fromPhone(T_MODE_SET, {FEAT_ALL}); s.run(1500);
  CHECK(s.count(PAT_MODE_CONFIRM, t0, N_MODE_ON) == 1);
  t0 = s.t;
  s.fromPhone(T_MODE_SET, {FEAT_ALL}); s.fromPhone(T_MODE_SET, {0x10}); s.run(1500);
  CHECK(s.count(PAT_MODE_CONFIRM, t0) == 0 && s.g.features() == FEAT_ALL);   // 相同或不認得的值不動作
}

TEST(switching_off_a_feature_stops_its_alert_soon) {
  for (int i = 0; i < 20; i++) {                                             // 在樣式的不同時間點關掉
    int hot = i & 1;
    Sim s; s.boot(); s.connect();
    if (hot) s.hot = 5500; else { s.cls = HAZ_BLADE; s.dist = 100; }
    s.run(3000 + i * 95); CHECK(s.g.arbiter().current().prio == 1);
    uint32_t t0 = s.t;
    s.fromPhone(T_MODE_SET, {(uint8_t)(hot ? FEAT_SHARP | FEAT_GRASP : FEAT_THERMAL | FEAT_GRASP)}); s.run(650);   // 500 ms 最短呈現 + 100 ms 靜默
    CHECK(s.count(PAT_DANGER, t0) == 0 && s.count(PAT_MODE_CONFIRM, t0, N_MODE_OFF) == 1);
  }
  Sim s; s.boot(); s.connect();                                              // 關掉別的功能，警示不能停
  s.hot = 5500; s.run(3000);
  uint32_t t0 = s.t;
  s.fromPhone(T_MODE_SET, {FEAT_THERMAL}); s.run(3000);
  CHECK(s.g.alerts() && s.count(PAT_DANGER, t0) >= 1 && s.count(PAT_MODE_CONFIRM, t0) == 0);
}

// ------------------------------------------------------------------ 五條安全規則（專題筆記 5.8）
TEST(rule1_danger_is_not_interrupted_by_lower_priority) {
  Sim s; s.boot(); s.connect();
  s.hot = 5500; s.run(500);
  uint32_t t0 = s.t;
  s.fromPhone(T_MODE_SET, {FEAT_THERMAL | FEAT_GRASP});                       // P2
  s.phone = false;                                                          // P2
  s.dist = 100;                                                             // P3
  s.run(8000);
  for (auto& p : s.played) if (p.t > t0) CHECK(p.prio == 1);
  t0 = s.t; s.hot = 2500; s.run(5000);                                       // 危險解除後才補上告知
  CHECK(s.count(PAT_ALERT_CLEARED, t0) == 1 && s.count(PAT_LINK_DEGRADED, t0) == 1);
  CHECK(s.count(PAT_MODE_CONFIRM, t0) == 0);                                 // 開關確認過了 8 秒，不補播
}

TEST(rule2_every_degradation_is_announced_once) {
  Sim s; s.run(100); s.g.sensorsReady(s.t); s.run(3000);
  CHECK(s.count(PAT_LINK_DEGRADED, 0) == 1);                                 // 開機就是獨立模式
  s.connect(); uint32_t t0 = s.t;
  s.vision = false; s.run(3000);
  CHECK(s.count(PAT_LINK_DEGRADED, t0) == 1 && s.events(EVT_DEGRADED, t0, DEG_VISION_STALE) == 1);
  s.vision = true; s.run(2500); t0 = s.t;
  s.xiao = false; s.run(4000);                                               // 整條斷掉：視覺過期與斷線只告知一次
  CHECK(s.count(PAT_LINK_DEGRADED, t0) == 1 && s.events(EVT_DEGRADED, t0, DEG_LINK) == 1);
  t0 = s.t;
  s.g.onBattery(true, 3600, 19, 0); s.run(3000);
  s.g.onBattery(true, 3500, 21, 0); s.run(3000);                             // 沒回升 3 % 不算離開
  CHECK(s.count(PAT_BATT_STAGE, t0) == 1 && s.g.battStage() == BATT_STAGE1);
}

TEST(rule3_clearing_is_an_active_event) {
  Sim s; s.boot(); s.connect();
  s.cls = HAZ_BLADE; s.dist = 100; s.run(2000); CHECK(s.g.alerts());
  uint32_t t0 = s.t;
  s.vision = false; s.run(4000);                                             // 資料中斷：不能說「解除」，要說「看不到了」
  CHECK(!s.g.alerts() && s.count(PAT_ALERT_CLEARED, t0) == 0 && s.count(PAT_LINK_DEGRADED, t0) == 1);
  s.dist = 600; s.hot = 5500; s.run(1000); t0 = s.t;
  s.thermal = false; s.run(3000);                                            // 感測器斷線：改成異常告知
  CHECK(s.count(PAT_ALERT_CLEARED, t0) == 0 && s.count(PAT_SYSTEM_FAULT, t0) > 0);
  t0 = s.t; s.hot = 2500; s.thermal = true; s.run(4000);
  CHECK(s.count(PAT_ALERT_CLEARED, t0) == 1);                                // 恢復後告知一次
}

TEST(rule4_unconfirmed_objects_feel_different) {
  Sim s; s.boot(); uint32_t t0 = s.t;
  s.dist = 120; s.run(3000);
  CHECK(s.count(PAT_UNKNOWN_OBJECT, t0) > 0 && s.count(PAT_NAV, t0 + 300) == 0 && s.events(EVT_UNKNOWN_OBJECT, t0) == 1);
  s.connect(); t0 = s.t; s.run(3000);
  CHECK(s.count(PAT_UNKNOWN_OBJECT, t0) == 0 && s.count(PAT_NAV, t0) > 0);
}

TEST(grasp_feedback_is_strong_enough_to_feel) {
  for (int unconfirmed = 0; unconfirmed < 2; unconfirmed++) {
    Sim s; s.boot(); if (!unconfirmed) s.connect();
    s.dist = 120; s.run(1000);
    int on[6] = {}, longest = 0;
    for (int k = 0; k < 600; k++) {                                          // 3 秒，一步 5 ms
      s.step();
      int n = 0;
      for (int i = 0; i < 6; i++) {
        if (s.out.duty[i]) { n++; on[i]++; CHECK(s.out.duty[i] == s.g.dutyCap()); } else on[i] = 0;
        if (on[i] > longest) longest = on[i];
      }
      CHECK(n <= 1);                                                         // 一次一顆，不會和四顆一起震的警示搞混
    }
    CHECK(longest * 5 >= 190 && longest * 5 <= 210);
  }
}

TEST(rule5_random_run_keeps_one_pattern_and_silence) {
  for (unsigned seed = 1; seed <= 20; seed++) {
    srand(seed);
    Sim s; s.boot();
    size_t from = s.played.size();
    for (int i = 0; i < 300; i++) {
      switch (rand() % 10) {
        case 0: s.dist = (uint16_t)(rand() % 3 ? 50 + rand() % 900 : 0); break;
        case 1: s.col = rand() % 8; break;
        case 2: s.hot = (int16_t)(2000 + rand() % 6000); break;
        case 3: s.cold = (int16_t)(rand() % 2500); break;
        case 4: s.cls = (uint8_t)(rand() % 5); break;
        case 5: s.phone = rand() % 4; s.vision = rand() % 4; s.xiao = rand() % 4; break;
        case 6: s.tof = rand() % 4; s.thermal = rand() % 4; break;
        case 7: s.fromPhone(T_MODE_SET, {(uint8_t)(rand() % 8)}); break;
        case 8: s.g.onBattery(rand() % 5, 3700, (uint8_t)(6 + rand() % 90), 0); break;
        default: break;
      }
      uint32_t end = s.t + (uint32_t)(rand() % 1500);
      while (s.t < end) {
        s.step();
        const Phrase& c = s.g.arbiter().current();
        uint8_t all = 0;
        for (int k = 0; k < c.n; k++) all |= c.step[k].motors;
        CHECK((s.motors() & ~all) == 0);                                     // 在動的馬達都屬於目前這一組樣式
        CHECK(!s.out.buzzer || c.buzzer);
      }
    }
    CHECK(s.minSilence >= SILENCE_MS);
    for (size_t i = from + 1; i < s.played.size(); i++) {                    // 危險警示至少播 500 ms，除非被 P0 蓋過
      const Played &a = s.played[i - 1], &b = s.played[i];
      if (a.prio <= 1 && b.prio >= a.prio) CHECK(b.t - a.t >= 500);
    }
  }
}

// ------------------------------------------------------------------ 異常、馬達、電量、測試狀態
TEST(fault_outranks_danger_but_other_sensor_keeps_warning) {
  Sim s; s.boot();
  s.hot = 5500; s.run(1000); uint32_t t0 = s.t;
  s.tof = false; s.run(1500);
  CHECK(s.count(PAT_SYSTEM_FAULT, t0) >= 1 && s.out.buzzer == (s.motors() != 0));
  s.run(20000);
  CHECK(s.count(PAT_SYSTEM_FAULT, t0) >= 4 && s.count(PAT_SYSTEM_FAULT, t0) <= 5);   // 3 次，之後每 10 s 一次
  CHECK(s.count(PAT_DANGER, t0 + 4000, ALERT_HOT_WARN) >= 5 && s.g.lifecycle() == LC_ERROR);
}

TEST(old_data_from_before_ready_is_not_a_fault) {
  Sim s; s.run(500);                                                         // 就緒前已經有資料
  s.thermal = s.tof = false; s.run(1500);                                    // ToF 載入韌體時匯流排被佔住
  s.g.sensorsReady(s.t); s.run(150); CHECK(!(s.g.errors() & (ERR_TOF | ERR_THERMAL)));
  s.thermal = s.tof = true; s.run(3000);
  CHECK(s.count(PAT_SYSTEM_FAULT, 0) == 0 && s.count(PAT_ALERT_CLEARED, 0) == 0);
  Sim d; d.thermal = false; d.run(500); d.g.sensorsReady(d.t); d.run(1500);  // 真的沒有資料還是要告知
  CHECK(d.count(PAT_SYSTEM_FAULT, 0) > 0);
}
TEST(short_dropout_is_not_announced) {
  Sim s; s.boot(); uint32_t t0 = s.t;
  s.tof = false; s.run(350); s.tof = true; s.run(1500);
  CHECK(s.count(PAT_SYSTEM_FAULT, t0) == 0 && s.count(PAT_ALERT_CLEARED, t0) == 0);
}

TEST(motors_start_one_by_one_and_respect_the_cap) {
  Sim s; s.boot();
  s.hot = 5500;
  while (!s.motors()) s.step();
  int steps = 0; uint8_t before = s.motors();
  while (s.motors() != M_ALL && steps < 20) {
    s.step(); steps++;
    uint8_t started = s.motors() & ~before;
    CHECK((started & (started - 1)) == 0);
    before = s.motors();
  }
  CHECK(steps == 3);
  CHECK(s.out.duty[1] == 173);                                              // 不知道電壓：3.0 ÷ 4.4
  s.g.onBattery(true, 4000, 80, 0); s.step(); CHECK(s.g.dutyCap() == 191);
  s.g.onBattery(true, 4000, 80, PWR_USB_PRESENT); CHECK(s.g.dutyCap() == 173);
  s.g.onBattery(true, 2900, 80, 0); CHECK(s.g.dutyCap() == 255);
}

TEST(weakest_strength_still_starts_the_motors) {
  auto duty = [](int32_t setting, uint16_t mv) {                               // 危險警示時的輸出強度
    Sim s; s.boot(); s.g.onBattery(true, mv, 80, 0); s.g.setParam(s.t, P_MOTOR_MAX, setting);
    s.hot = 7000; s.run(500);
    CHECK(s.motors() == M_ALL);
    return (int)s.out.duty[1];
  };
  for (uint16_t mv = 3000; mv <= 4300; mv = (uint16_t)(mv + 100)) {
    const int weak = duty(64, mv), middle = duty(160, mv), strong = duty(255, mv);
    CHECK(weak * mv / 255 >= (int)MOTOR_START_MV - 20 && weak * mv / 255 <= (int)MOTOR_START_MV);   // 不管電池剩多少都一樣
    CHECK(weak < middle && middle < strong && strong == 255 * (int)MOTOR_MAX_MV / mv);
  }
}

TEST(every_prompt_uses_motors_that_exist) {                                  // 用到沒裝的馬達 = 使用者什麼都感覺不到
  std::vector<Phrase> all = {phraseFault()};
  for (int k = ALERT_SHARP; k < ALERT_KINDS; k++) all.push_back(phraseAlert((AlertKind)k));
  for (int n = 0; n < NOTICES; n++) all.push_back(phraseNotice((Notice)n, BATT_STAGE2));
  for (Side side : {LEFT, MIDDLE, RIGHT}) {
    Nav nav; nav.mm = 100; nav.side = side; all.push_back(phraseNav(nav, true, true));
    Temp temp; temp.hot = 4000; temp.hotSide = side; all.push_back(phraseTemp(temp, 5000));
  }
  for (auto& p : all) {
    CHECK(p.n > 0);
    for (int i = 0; i < p.n; i++) CHECK(p.step[i].motors && !(p.step[i].motors & ~0x3A));
  }
}

TEST(prompts_tell_left_from_right) {
  const struct { Side side; uint8_t nav, temp; } PLACES[] = {{LEFT, M_LEFT, M_LEFT}, {MIDDLE, M_FRONT, M_BACK}, {RIGHT, M_RIGHT, M_RIGHT}};
  for (auto& p : PLACES) {
    Nav nav; nav.mm = 600; nav.side = p.side; CHECK(phraseNav(nav, false, false).step[0].motors == p.nav);
    Temp temp; temp.hot = 4000; temp.hotSide = p.side; CHECK(phraseTemp(temp, 5000).step[0].motors == p.temp);
  }
  Phrase link = phraseNotice(N_LINK, 0);                                      // 連線不穩：左、後、右輪流
  CHECK(link.step[0].motors == M_LEFT && link.step[1].motors == M_BACK && link.step[2].motors == M_RIGHT);
  auto felt = [](Sim& s, uint32_t ms) { uint8_t m = 0; for (uint32_t end = s.t + ms; s.t < end;) { s.step(); m |= s.motors(); } return m; };
  Sim h; h.boot(); h.connect();
  h.fromPhone(T_MODE_SET, {FEAT_THERMAL}); h.run(1500);
  h.hot = 4000; h.run(1500); CHECK(felt(h, 1000) == M_LEFT);                  // 熱源在左邊
  h.hot = 6500; h.run(1500); CHECK(felt(h, 2000) == M_ALL);                   // 危險：全部震
  for (int off : {0, (int)M_LEFT}) {                                          // 低電量是左右一起震；只關左邊那顆時不換邊、不補
    Sim s; s.boot(); s.connect();
    s.setParam(P_MOTOR_MASK, M_ALL & ~off);
    s.fromPhone(T_MODE_SET, {0}); s.run(3000);
    s.g.onBattery(true, 3600, 15, 0); CHECK((felt(s, 1500) & ~M_BACK) == (M_SIDES & ~off));   // 後面那顆可能還在播別的告知
  }
}

TEST(low_battery_stages) {
  Sim s; s.boot(); s.connect();
  s.g.onBattery(true, 3600, 15, 0); s.run(3000);
  CHECK(!s.g.connected() && s.g.lifecycle() == LC_LOW_BATTERY && s.last(T_HB_SENSOR)->p[1] == BATT_STAGE1);
  s.g.onBattery(true, 3500, 8, 0); s.thermal = false; s.dist = 600; s.run(3000);
  CHECK(!s.g.thermalWanted() && !(s.g.errors() & ERR_THERMAL));              // 刻意關閉，不算異常
  s.dist = 100; s.run(1000); CHECK(s.g.alerts() == 1 << ALERT_DISTANCE);
  uint32_t t0 = s.t; s.dist = 600; s.run(3000);
  s.g.onBattery(true, 3200, 2, 0); s.run(5000);
  CHECK(s.count(PAT_SHUTDOWN_IMMINENT, t0) == 1);
  s.dist = 100; s.run(2000); CHECK(!s.motors());
}

TEST(silence_of_an_empty_battery_ends_with_usb_power) {
  Sim s; s.boot(); s.g.onBattery(true, 3500, 6, 0); s.run(3000);
  uint32_t t0 = s.t;
  s.g.onBattery(true, 3200, 2, 0); CHECK(!s.g.muted()); s.run(4000);
  CHECK(s.g.muted() && s.count(PAT_SHUTDOWN_IMMINENT, t0) == 1);
  s.dist = 100; s.run(2000); CHECK(s.g.alerts() && !s.motors()); t0 = s.t;
  s.g.onBattery(true, 3300, 2, PWR_USB_PRESENT); CHECK(!s.g.muted()); s.run(3000);           // 階段沒變，警示馬上回來
  CHECK(s.g.battStage() == BATT_SHUTDOWN && s.count(PAT_DANGER, t0, ALERT_DISTANCE) > 0);
  CHECK(s.count(PAT_SHUTDOWN_IMMINENT, t0) == 0 && s.count(PAT_BATT_STAGE, t0) == 0);        // 說過的不再說
  s.dist = 600; s.run(3000); t0 = s.t;
  s.g.onBattery(true, 3200, 2, 0); s.run(4000);                                              // 還沒充到就拔掉：先說一次才安靜
  CHECK(s.g.muted() && s.count(PAT_SHUTDOWN_IMMINENT, t0) == 1);
  s.dist = 100; s.run(1000); s.dist = 600; s.run(1000); t0 = s.t;                            // 靜音期間來了又走的東西
  s.g.onBattery(true, 3500, 12, PWR_USB_PRESENT); s.run(3000);
  CHECK(s.g.battStage() == BATT_STAGE2 && s.count(PAT_ALERT_CLEARED, t0) == 0 && s.count(PAT_BATT_STAGE, t0) == 0);
  Sim q; q.boot(); t0 = q.t; q.g.onBattery(true, 3500, 6, 0);                                // 「電量不足」還沒說完就用完了
  q.g.onBattery(true, 3200, 2, 0); q.run(6000); q.g.onBattery(true, 3300, 2, PWR_USB_PRESENT); q.run(3000);
  CHECK(q.count(PAT_SHUTDOWN_IMMINENT, t0) == 1 && q.count(PAT_BATT_STAGE, t0) == 0);
  Sim u; u.boot(); t0 = u.t; u.g.onBattery(true, 3300, 2, PWR_USB_PRESENT); u.run(4000);     // 一開始就接著 USB：只說電量不足
  CHECK(!u.g.muted() && u.count(PAT_SHUTDOWN_IMMINENT, t0) == 0 && u.count(PAT_BATT_STAGE, t0) == 1);
}

TEST(haptic_test_mode) {
  Sim s; s.boot();
  std::vector<uint8_t> cmd = {7, 0, PAT_TEST_CONST, 15, 0xF4, 0x01, 0, 160, 0, 0, 0, 255};
  s.setParam(P_TEST_MODE, 1); CHECK(s.last(T_PARAM_VALUE)->p[1] == RES_REJECTED);     // 沒連線不能進測試
  s.connect();
  s.fromPhone(T_HAPTIC_TEST, cmd); CHECK(s.last(T_EVENT)->p[5] == 1);                 // 不在測試狀態
  s.setParam(P_TEST_MODE, 1); CHECK(s.g.lifecycle() == LC_TEST);
  s.hot = 7000; s.run(1000); CHECK(!s.motors());                                      // 測試時沒有警示
  s.fromPhone(T_HAPTIC_TEST, cmd);
  const Msg* m = s.last(T_EVENT);
  CHECK(m->p[5] == 0 && m->p[6] == 0x22 && get16(&m->p[10]) == 500 && get32(&m->p[12]) == 7);
  s.run(100); CHECK(s.out.duty[1] == 160 && s.out.duty[5] == 173 && s.out.duty[0] == 0);
  s.run(500); CHECK(!s.motors());
  cmd[2] = PAT_TEST_ACCEL; cmd[4] = 0x88; cmd[5] = 0x13;                               // 5 s 漸快
  s.fromPhone(T_HAPTIC_TEST, cmd);
  std::vector<uint32_t> on; uint8_t was = 0;
  for (int i = 0; i < 1000; i++) { s.step(); if (s.out.duty[1] && !was) on.push_back(s.t); was = s.out.duty[1]; }
  CHECK(on.size() > 5 && on[1] - on[0] > 700 && on.back() - on[on.size() - 2] < 400);
  s.phone = false; s.run(500); CHECK(s.g.lifecycle() != LC_TEST);                     // 斷線自動離開
  s.run(1000); CHECK(s.count(PAT_DANGER, 0) > 0);
}

// ------------------------------------------------------------------ 硬體測試
static std::vector<uint8_t> testRun(uint8_t item, uint8_t arg = 0, uint8_t value = 0, uint16_t ms = 0) {
  return {item, arg, value, 0, (uint8_t)ms, (uint8_t)(ms >> 8)};
}
static int results(const Sim& s, uint32_t since, uint8_t item, uint8_t verdict) {
  int n = 0;
  for (auto& m : s.sent) n += m.t >= since && m.type == T_TEST_RESULT && m.p[0] == item && m.p[1] == verdict;
  return n;
}

TEST(motor_test_works_without_sensors_and_ends_itself) {
  Sim s; s.boot();
  s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR, 5)); CHECK(s.last(T_TEST_RESULT)->p[1] == TV_REJECTED);   // 手機還沒連穩
  s.connect(); s.tof = s.thermal = false; s.run(3000);
  uint32_t t0 = s.t;
  s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR, 5, 120, 400)); s.run(200);
  CHECK(s.motors() == M_FRONT && s.out.duty[4] == 120 && results(s, t0, TI_MOTOR, TV_RUNNING) == 1);
  CHECK(get16(&s.last(T_TEST_RESULT)->p[2]) == (5 << 8 | 120));
  s.run(200); CHECK(results(s, t0, TI_MOTOR, TV_CHECK) == 1);
  s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR, 0, 0, 60000)); s.run(200); CHECK(s.motors() == M_ALL && s.out.duty[1] == 173);
  s.run(4700); CHECK(s.motors() == M_ALL && results(s, t0, TI_MOTOR, TV_CHECK) == 1);
  s.run(200); CHECK(results(s, t0, TI_MOTOR, TV_CHECK) == 2);                 // 最久 5 秒
  for (uint8_t none : {1, 3, 7}) { s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR, none)); CHECK(s.last(T_TEST_RESULT)->p[1] == TV_REJECTED); }
  s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR_RAMP, 0)); CHECK(s.last(T_TEST_RESULT)->p[1] == TV_REJECTED);
}

TEST(motor_sequence_and_ramp) {
  Sim s; s.boot(); s.dist = 0; s.run(500);
  std::vector<uint8_t> order; uint8_t was = 0;
  s.g.runTest(s.t, TestRequest(TI_MOTOR_SEQ, 0, 0, 0, false));
  for (int i = 0; i < 1300; i++) { s.step(); if (s.motors() && !was) order.push_back(s.motors()); was = s.motors(); }
  CHECK((order == std::vector<uint8_t>{M_BACK, M_LEFT, M_FRONT, M_RIGHT}));
  uint32_t t0 = s.t; int top = 0;
  s.g.runTest(s.t, TestRequest(TI_MOTOR_RAMP, 5, 0, 0, false));
  for (int i = 0; i < 3000; i++) { s.step(); if (s.out.duty[4] > top) { CHECK(s.out.duty[4] <= top + 40); top = s.out.duty[4]; } }
  CHECK(top == 170 && results(s, t0, TI_MOTOR_RAMP, TV_RUNNING) == 14 && results(s, t0, TI_MOTOR_RAMP, TV_CHECK) == 1);
  s.g.runTest(s.t, TestRequest(TI_MOTOR_SEQ, 0, 0, 0, false)); s.run(100); CHECK(s.motors());
  s.g.runTest(s.t, TestRequest(TI_STOP, 0, 0, 0, false)); s.step(); CHECK(!s.motors());
}

TEST(motor_test_without_a_strength_feels_like_a_warning) {
  for (uint8_t item : {TI_MOTOR, TI_MOTOR_SEQ}) {
    Sim s; s.boot(); s.g.onBattery(true, 3700, 80, 0); s.g.setParam(s.t, P_MOTOR_MAX, 64);
    s.g.runTest(s.t, TestRequest(item, 2, 0, 500, false)); s.run(100);
    const uint8_t tested = s.out.duty[1];
    s.run(4500); s.hot = 7000; s.run(500);
    CHECK(tested && tested < s.g.dutyCap() && tested == s.out.duty[1]);
  }
}

TEST(motor_test_never_hides_danger) {
  Sim s; s.boot(); s.connect();
  s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR_SEQ)); s.run(300);
  uint32_t t0 = s.t; s.hot = 7000; s.run(700);
  CHECK(s.count(PAT_DANGER, t0) > 0 && results(s, t0, TI_MOTOR_SEQ, TV_STOPPED) == 1);
  s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR, 4)); CHECK(s.last(T_TEST_RESULT)->p[1] == TV_REJECTED);
  s.hot = 2500; s.run(3000);
  s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR_RAMP, 4)); s.run(100);
  t0 = s.t; s.phone = false; s.run(500); CHECK(results(s, t0, TI_MOTOR_RAMP, TV_STOPPED) == 1);   // 手機斷線就停
}

TEST(buzzer_test_is_bounded_and_ignores_the_setting) {
  Sim s; s.boot(); s.connect(); s.dist = 0; s.setParam(P_BUZZER, 0); s.run(500);
  s.fromPhone(T_TEST_RUN, testRun(TI_BUZZER, 0, 0, 200));
  int on = 0; for (int i = 0; i < 200; i++) { s.step(); on += s.out.buzzer; }
  CHECK(on >= 38 && on <= 41);
  s.fromPhone(T_TEST_RUN, testRun(TI_BUZZER, 0, 0, 60000));
  on = 0; for (int i = 0; i < 1000; i++) { s.step(); on += s.out.buzzer; }
  CHECK(on >= 398 && on <= 401);
}

TEST(wire_watch_pauses_warnings_and_comes_back) {
  Sim s; CHECK(!s.g.setService(0, true));                                    // 開機中不行
  s.boot(); s.connect();
  uint32_t t0 = s.t;
  CHECK(s.g.setService(s.t, true)); s.tof = s.thermal = false; s.hot = 7000; s.run(3000);
  CHECK(s.g.lifecycle() == LC_TEST && !s.motors() && s.count(PAT_SYSTEM_FAULT, t0) == 0 && !s.g.alerts());
  s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR, 0, 100, 1000)); s.run(300); CHECK(s.motors() == M_ALL);   // 邊震邊看線會不會斷
  s.run(1000); s.tof = s.thermal = true; s.run(200);
  CHECK(s.g.setService(s.t, false)); s.run(1000);
  CHECK(s.g.lifecycle() == LC_RUNNING && (s.g.alerts() & 1 << ALERT_HOT_STRONG) && s.count(PAT_SYSTEM_FAULT, t0) == 0);
}

TEST(wire_watch_forgets_how_near_the_blade_was) {
  Sim s; s.boot(); s.connect(); s.cls = HAZ_BLADE; s.dist = 100; s.run(500);
  CHECK(s.g.alerts() & 1 << ALERT_SHARP);
  CHECK(s.g.setService(s.t, true)); s.dist = 600; s.tof = false; s.run(3000);   // 監看的時候刀拿遠了
  const uint32_t t0 = s.t;
  CHECK(s.g.setService(s.t, false)); s.run(200); s.tof = true; s.run(1000);
  CHECK(s.g.lifecycle() == LC_RUNNING && s.count(PAT_DANGER, t0) == 0);
}

TEST(other_tests_are_queued_for_the_hardware_layer) {
  Sim s; s.boot(); s.connect(); TestRequest r; TestReport rep;
  s.fromPhone(T_TEST_RUN, testRun(TI_LED, 2)); s.fromPhone(T_TEST_RUN, testRun(TI_WIRES, 0, 0, 30000));
  CHECK(s.g.takeTest(&r) && r.item == TI_LED && r.arg == 2 && r.fromPhone);
  CHECK(s.g.takeTest(&r) && r.item == TI_WIRES && r.ms == 30000 && !s.g.takeTest(&r));
  for (int i = 0; i < 9; i++) s.fromPhone(T_TEST_RUN, testRun(TI_OLED));
  CHECK(s.last(T_TEST_RESULT)->p[1] == TV_REJECTED);                         // 佇列滿了要說，不能默默丟掉
  while (s.g.takeTest(&r)) {}
  while (s.g.takeReport(&rep)) {}
  std::string text; for (int i = 0; i < 70; i++) text += "\xE7\xB7\x9A";       // 210 bytes 的中文
  s.g.testResult(s.t, TI_TOF, TV_FAIL, 5, ("a" + text).c_str());
  const Msg* m = s.last(T_TEST_RESULT);
  CHECK(m->p[0] == TI_TOF && m->p[1] == TV_FAIL && get16(&m->p[2]) == 5 && (m->p.size() - 5) % 3 == 0 && m->p.size() <= 184);
  CHECK(s.g.takeReport(&rep) && strlen(rep.text) == m->p.size() - 4 && !s.g.takeReport(&rep));
  s.fromPhone(T_TEST_RUN, {TI_MOTOR, 1}); s.run(50); CHECK(!s.g.takeTest(&r));   // 太短的封包
}

TEST(protocol_version_mismatch_ignores_phone) {
  Sim s; s.boot(); s.phone = true;
  std::vector<uint8_t> p(18); p[0] = 2; p[1] = XF_PHONE_CTRL | XF_CAM_OK;
  for (int i = 0; i < 10; i++) { s.uart(T_HB_XIAO, (uint8_t)i, p); s.run(100); }
  s.fromPhone(T_MODE_SET, {0});
  CHECK(!s.g.connected() && (s.g.errors() & ERR_PROTO_MISMATCH) && s.g.features() == FEAT_ALL);
}

TEST(broken_packets_do_nothing) {
  Sim s; s.boot(); s.connect();
  s.fromPhone(T_VISION_RESULT, {0, 0, 0}); s.fromPhone(T_VISION_RESULT, {0, 0, 0, 0, 0, 0, 0, 0, 200});
  s.fromPhone(T_PARAM_SET, {1, 0}); s.fromPhone(T_HAPTIC_TEST, {}); s.fromPhone(T_MODE_SET, {}); s.fromPhone(0x3F, {1, 2, 3});
  srand(3);
  for (int i = 0; i < 20000; i++) { uint8_t b = (uint8_t)rand(); s.g.onUart(s.t, &b, 1); if (i % 50 == 0) s.step(); }
  s.run(1000);
  CHECK(s.g.features() == FEAT_ALL);
}

// ------------------------------------------------------------------ 2026-12-24 審查時找到的問題
TEST(switching_sharp_off_is_not_a_lost_recognition) {   // 手機照規定停送結果，不能說成「辨識不可用」
  Sim s; s.boot(); s.connect(); s.run(2000);
  uint32_t t0 = s.t;
  s.fromPhone(T_MODE_SET, {FEAT_THERMAL | FEAT_GRASP}); s.vision = false; s.run(4000);
  CHECK(!s.g.visionOk() && s.count(PAT_MODE_CONFIRM, t0) == 1 && s.count(PAT_LINK_DEGRADED, t0) == 0);
}

TEST(notices_are_dropped_when_their_cause_is_gone) {
  Sim s; s.boot(); s.connect(); s.run(2000);
  s.hot = 7000; s.run(1000);
  s.vision = false; s.run(800); s.vision = true; s.run(5000);                  // 警示期間辨識斷了一下，已經恢復
  uint32_t t0 = s.t; s.hot = 2500; s.run(5000);
  CHECK(s.count(PAT_ALERT_CLEARED, t0) == 1 && s.count(PAT_LINK_DEGRADED, t0) == 0);
}

TEST(one_failed_gauge_read_does_not_change_the_battery_stage) {
  Sim s; s.boot(); s.connect(); s.thermal = false;
  s.g.onBattery(true, 3500, 8, 0); s.run(5000);
  uint32_t t0 = s.t; size_t n = s.played.size();
  s.g.onBattery(false, 0, 0, 0); s.run(1000);
  CHECK((s.g.errors() & ERR_FUEL_GAUGE) && !s.g.thermalWanted());
  s.g.onBattery(true, 3500, 8, 0); s.run(5000);
  CHECK(s.count(PAT_SYSTEM_FAULT, t0) == 0 && s.count(PAT_BATT_STAGE, t0) == 0 && s.played.size() >= n);
}

TEST(thermal_camera_gets_time_to_start_after_charging) {
  Sim s; s.boot(); s.connect(); s.hot = 7000; s.run(1000);
  s.g.onBattery(true, 3500, 8, 0); s.run(500); s.thermal = false; s.hot = 2500; s.run(20000);
  CHECK(s.g.temp().hot == TEMP_INVALID);                                      // 關掉之後不留舊的溫度
  uint32_t t0 = s.t;
  s.g.onBattery(true, 3700, 14, PWR_USB_PRESENT); s.run(1200); s.thermal = true; s.run(3000);
  CHECK(s.count(PAT_SYSTEM_FAULT, t0) == 0 && !(s.g.errors() & ERR_THERMAL));
  s.thermal = false; s.run(2000); CHECK(s.g.errors() & ERR_THERMAL);          // 真的壞掉還是要說
}

TEST(thermal_frames_without_any_valid_pixel_are_a_fault) {
  Sim s; s.boot(); s.hot = 7000; s.run(1000); CHECK(s.g.alerts());
  s.thermal = false;
  static int16_t none[768];
  for (auto& v : none) v = TEMP_INVALID;
  uint32_t t0 = s.t;
  for (int i = 0; i < 16; i++) { s.g.onThermal(s.t, none); s.run(125); }
  CHECK((s.g.errors() & ERR_THERMAL) && s.count(PAT_SYSTEM_FAULT, t0) > 0);
}

TEST(glove_starts_warning_even_if_a_sensor_never_finishes_starting) {
  Sim s; s.tof = false; s.hot = 7000; s.run(19000);
  CHECK(s.g.lifecycle() == LC_INIT && !s.motors());
  s.run(4000); CHECK((s.g.alerts() & 1 << ALERT_HOT_STRONG) && s.count(PAT_DANGER, 0) > 0);
}

TEST(stronger_danger_does_not_wait_for_the_long_pause) {
  uint32_t worst = 0;
  for (int start = 0; start < 50; start++) {
    Sim s; s.boot(); s.hot = 5500; s.run(3000 + start * 40);
    uint32_t t0 = s.t; s.hot = 7000;
    while (!s.count(PAT_DANGER, t0, ALERT_HOT_STRONG) && s.t < t0 + 5000) s.step();
    if (s.t - t0 > worst) worst = s.t - t0;
  }
  CHECK(worst < 1500);
}

TEST(two_changes_in_a_row_are_both_confirmed) {
  Sim s; s.boot(); s.connect(); s.run(2000);
  uint32_t t0 = s.t;
  s.fromPhone(T_MODE_SET, {FEAT_THERMAL | FEAT_GRASP}); s.run(300);
  s.fromPhone(T_MODE_SET, {FEAT_GRASP}); s.run(3000);
  CHECK(s.count(PAT_MODE_CONFIRM, t0) == 2);
}

TEST(cues_of_a_switched_off_back_motor_move_to_the_sides) {
  Sim s; s.boot(); s.connect(); s.setParam(P_MOTOR_MASK, M_ALL & ~M_BACK); s.run(2000);
  s.fromPhone(T_MODE_SET, {FEAT_THERMAL | FEAT_GRASP}); s.dist = 0;
  uint8_t felt = 0; for (int i = 0; i < 200; i++) { s.step(); felt |= s.motors(); }
  CHECK(felt == M_SIDES);
}

TEST(motor_test_does_not_restart_the_fault_alarm) {
  Sim s; s.boot(); s.connect(); s.thermal = false; s.run(15000);                         // 三次連播已經結束，之後每 10 秒提醒一次
  uint32_t t0 = s.t;
  s.fromPhone(T_TEST_RUN, testRun(TI_MOTOR, 4, 100, 500)); s.run(9000);
  CHECK(s.count(PAT_SYSTEM_FAULT, t0) <= 1);
}

TEST(losing_the_phone_after_switching_sharp_off_is_announced_once) {
  Sim s; s.boot(); s.connect(); s.run(2000); uint32_t t0 = s.t;
  s.fromPhone(T_MODE_SET, {6}); s.vision = false; s.run(1500);
  CHECK(s.count(PAT_LINK_DEGRADED, t0) == 0);
  s.phone = false; s.run(4000); CHECK(s.count(PAT_LINK_DEGRADED, t0) == 1);
}

TEST(a_phone_that_is_back_is_not_announced_as_lost) {
  Sim s; s.boot(); s.connect(); s.fromPhone(T_MODE_SET, {6}); s.vision = false; s.run(4000);
  s.hot = 7000; s.run(1000); uint32_t t0 = s.t;
  s.phone = false; s.run(3000); s.phone = true; s.run(5000); s.hot = 2500; s.run(4000);
  CHECK(s.count(PAT_ALERT_CLEARED, t0) == 1 && s.count(PAT_LINK_DEGRADED, t0) == 0);
}

TEST(low_battery_does_not_say_that_a_broken_camera_is_fine) {
  Sim s; s.boot(); s.hot = 7000; s.thermal = false; s.run(4000);
  uint32_t t0 = s.t;
  s.g.onBattery(true, 3500, 8, 0); s.run(6000);
  CHECK(s.count(PAT_ALERT_CLEARED, t0) == 0 && s.count(PAT_BATT_STAGE, t0) == 1);
}

TEST(a_second_broken_sensor_is_announced_too) {
  Sim s; s.boot(); s.thermal = false; s.run(6500);                                       // 三次連播已經結束
  uint32_t t0 = s.t;
  s.tof = false; s.run(350); s.tof = true; s.run(1000); CHECK(s.count(PAT_SYSTEM_FAULT, t0) == 0);
  s.tof = false; s.run(1500); CHECK(s.count(PAT_SYSTEM_FAULT, t0) >= 1);
}

TEST(readings_from_before_the_wire_watch_do_not_warn) {
  Sim s; s.boot(); s.connect(); s.hot = 7000; s.run(1000);
  s.g.setService(s.t, true); s.tof = s.thermal = false; s.run(5000);
  uint32_t t0 = s.t;
  s.g.setService(s.t, false); s.run(3000);                                               // 感測器沒有回來
  CHECK(s.count(PAT_DANGER, t0) == 0 && s.count(PAT_SYSTEM_FAULT, t0) > 0);
}

TEST(warm_side_does_not_flicker_at_a_border) {
  Temp t; int changes = 0;
  for (int i = 0; i < 80; i++) {
    static int16_t c[768];
    for (auto& v : c) v = 2200;
    c[i % 2 ? 19 : 20] = c[32 + 20] = 4000;    // 30 cm 遠時中心在離手中心 30 或 39 mm，右邊的界線是 35 mm
    Side was = t.hotSide;
    t = readTemp(c, was);
    changes += t.hotSide != was;
  }
  CHECK(changes <= 1);
}

TEST(test_mode_is_refused_during_the_wire_watch) {
  Sim s; s.boot(); s.connect(); CHECK(s.g.setService(s.t, true)); s.run(100);
  uint32_t t0 = s.t;
  for (int on = 0; on < 2; on++) { s.setParam(P_TEST_MODE, on); CHECK(s.last(T_PARAM_VALUE)->p[1] == RES_REJECTED); s.run(50); }
  s.fromPhone(T_HAPTIC_TEST, {1, 0, PAT_TEST_CONST, 15, 0xF4, 0x01, 0, 160, 0, 0, 0, 255});
  CHECK(s.last(T_EVENT)->p[4] == EVT_HAPTIC_TEST && s.last(T_EVENT)->p[5] == 1);
  s.run(100); CHECK(!s.motors() && s.events(EVT_LIFECYCLE_CHANGED, t0) == 0 && s.g.lifecycle() == LC_TEST);
}

// ------------------------------------------------------------------ 「解除」只能在真的解除時說
TEST(cleared_is_never_said_about_a_danger_nobody_measured_as_gone) {
  for (int battery = 0; battery < 2; battery++) {                                        // 70 °C 一直在眼前
    Sim s; s.boot(); s.connect(); s.hot = 7000; s.run(3000);
    s.tof = false; s.run(2000); s.tof = true; s.run(3000);                               // 警示期間 ToF 壞了又好：「解除」在排隊
    uint32_t t0 = s.t;
    if (battery) s.g.onBattery(true, 3500, 8, 0);                                        // 電量低，關掉熱像
    s.thermal = false; s.run(9000);
    CHECK(!s.g.alerts() && s.count(PAT_ALERT_CLEARED, t0) == 0);
    CHECK(s.count(battery ? PAT_BATT_STAGE : PAT_SYSTEM_FAULT, t0) >= 1);
  }
  Sim s; s.boot(); s.connect(); s.hot = 7000; s.cls = HAZ_BLADE; s.dist = 100; s.run(3000);
  uint32_t t0 = s.t;
  s.thermal = false; s.run(5000); s.cls = HAZ_NONE; s.dist = 600; s.run(5000);           // 刀子拿走了，但沒人知道燙的東西還在不在
  CHECK(!s.g.alerts() && s.count(PAT_ALERT_CLEARED, t0) == 0);
  s.cls = HAZ_BLADE; s.dist = 100; s.run(3000); s.cls = HAZ_NONE; s.dist = 600; s.run(5000);
  CHECK(s.count(PAT_ALERT_CLEARED, t0) == 1);                                            // 之後新的一波只有刀子，照常說解除
  t0 = s.t; s.hot = 2500; s.thermal = true; s.run(3000);
  CHECK(s.count(PAT_ALERT_CLEARED, t0) == 1);                                            // 熱像恢復，量到安全了
}

TEST(sensor_that_fails_again_takes_back_the_waiting_cleared) {                           // 接觸不良：剛恢復又斷
  Sim s; s.boot(); s.tof = false; s.run(700); CHECK(s.g.arbiter().current().pattern == PAT_SYSTEM_FAULT);
  uint32_t t0 = s.t;
  s.tof = true; s.run(130); CHECK(!(s.g.errors() & ERR_TOF) && s.g.arbiter().pending(N_CLEARED));
  s.tof = false; s.run(5000); CHECK(s.count(PAT_ALERT_CLEARED, t0) == 0);
  s.tof = true; s.run(3000); CHECK(s.count(PAT_ALERT_CLEARED, t0) == 1);
}

TEST(cleared_from_before_the_wire_watch_is_not_said_after_it) {
  Sim s; s.boot(); s.connect(); s.hot = 7000; s.run(1000);
  s.hot = 2500; while (!s.g.arbiter().pending(N_CLEARED) && s.t < 20000) s.step();
  CHECK(s.g.setService(s.t, true)); s.tof = s.thermal = false; s.run(5000);
  uint32_t t0 = s.t;
  s.g.setService(s.t, false); s.run(5000);                                               // 感測器沒有回來
  CHECK(s.count(PAT_ALERT_CLEARED, t0) == 0 && s.count(PAT_SYSTEM_FAULT, t0) > 0);
}

TEST(end_of_an_announced_fault_is_told_whichever_sensor_returns_first) {
  int faults = 0;
  for (int start = 0; start < 325; start += 5) {                                         // 感測頭的線鬆了一下，兩顆一起斷
    Sim s; s.boot(); s.run(start); uint32_t t0 = s.t;
    s.tof = s.thermal = false; s.run(550); s.tof = s.thermal = true; s.run(5000);
    int told = s.count(PAT_SYSTEM_FAULT, t0) > 0;
    faults += told;
    CHECK(s.count(PAT_ALERT_CLEARED, t0) == told);
  }
  CHECK(faults > 50);
}

TEST(late_ready_does_not_make_a_dead_sensor_look_repaired) {                             // 20 秒就先開始了，30 秒 ToF 才放棄啟動
  Sim s; s.tof = false; s.run(31000); CHECK(s.count(PAT_SYSTEM_FAULT, 0) >= 3);
  s.g.sensorsReady(s.t); s.run(5000);
  CHECK((s.g.errors() & ERR_TOF) && s.count(PAT_ALERT_CLEARED, 0) == 0 && s.events(EVT_RECOVERED, 0, DEG_SENSOR) == 0);
}

TEST(distances_from_before_a_gap_are_forgotten) {
  for (int watch = 0; watch < 2; watch++) {                                              // 斷線或線路監看期間刀子拿走了，辨識還在報
    Sim s; s.boot(); s.connect(); s.cls = HAZ_BLADE; s.dist = 100; s.run(2000); CHECK(s.g.alerts());
    if (watch) s.g.setService(s.t, true);
    s.tof = s.thermal = false; s.run(5000);
    if (watch) s.g.setService(s.t, false);
    s.run(100); uint32_t t0 = s.t;
    s.dist = 0; s.tof = s.thermal = true; s.run(2000);
    CHECK(s.events(EVT_ALERT_ON, t0) == 0 && s.count(PAT_DANGER, t0) == 0);
  }
  Sim s; s.boot(); s.connect(); s.cls = HAZ_BLADE; s.run(1000);                          // 反過來：恢復時刀子就在眼前，不能先說解除
  s.tof = false; s.run(6000); uint32_t t0 = s.t;
  s.dist = 100; s.tof = true; s.run(1500);
  CHECK(s.g.alerts() == 1 << ALERT_SHARP && s.count(PAT_ALERT_CLEARED, t0) == 0);
}

TEST(old_times_do_not_look_new_when_the_clock_wraps) {                                   // 毫秒計時約 49.7 天歸零
  const uint32_t ready = 3000000000u, camera = 0u - THERMAL_START_MS - 1;                // 開始的時間；thermalOffAt_ 的初始值
  for (uint32_t again : {ready, camera}) {
    Sim s; s.t = ready; s.boot(); s.thermal = false; s.run(6000); CHECK(s.count(PAT_SYSTEM_FAULT, 0) >= 3);
    s.t = again - 5000; s.run(7000);
    CHECK((s.g.errors() & ERR_THERMAL) && s.count(PAT_ALERT_CLEARED, 0) == 0);
  }
}
