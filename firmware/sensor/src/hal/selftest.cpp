// 硬體測試：原本獨立的 bb_test（逐項檢查）與 line_watch（線路監看）併進主韌體。
// 手機送 TEST_RUN、序列埠打指令，都變成同一種 TestRequest；結果同時送給手機並印在序列埠。
// 馬達與蜂鳴器的測試在 src/core/bench.*，因為它們要和危險警示協調。
#include <atomic>
#include "board.h"

using namespace ts;

static const char* const LINE_TEXT[] = {"低（沒電、短路到地或晶片卡住）", "正常", "碰到 3V3", "線沒接通"};

static void report(uint8_t item, uint8_t verdict, uint16_t value, const char* fmt, ...) __attribute__((format(printf, 4, 5)));
static void report(uint8_t item, uint8_t verdict, uint16_t value, const char* fmt, ...) {
  char b[256];                                   // 太長時由 testResult 截短，它不會切斷中文字
  va_list ap;
  va_start(ap, fmt);
  vsnprintf(b, sizeof(b), fmt, ap);
  va_end(ap);
  GloveGuard g;
  glove.testResult(millis(), item, verdict, value, b);
}

// ------------------------------------------------------------------ 自動檢查
// 感測器任務一直在跑，所以熱像、ToF、UART 是看「這 1 秒內」的幀數與錯誤數，不重新初始化
struct Counts { uint32_t tofFrames, tofErrors, irFrames, irErrors; uint16_t crcHere, crcXiao; };
static Counts from;
static uint32_t fromAt = 0;
static uint16_t todo = 0;                        // 還沒做的項目，位元 = TestItem
static bool all = false;
static int passed = 0, failed = 0;

static Counts countsNow() {
  GloveGuard g;
  return {tofStats.frames, tofStats.errors, thermalStats.frames, thermalStats.errors, glove.crcErrors(), glove.xiao().crcErrors};
}

static void listAddresses(char* out, size_t cap, const uint8_t* a, int n) {
  size_t len = 0;
  out[0] = 0;
  for (int i = 0; i < n && len + 6 < cap; i++) len += snprintf(out + len, cap - len, " 0x%02X", a[i]);
}

static bool testI2c0() {
  uint8_t a[8];
  char list[48];
  int n = scanHead(a, 8);
  bool ir = false, tof = false;
  for (int i = 0; i < n; i++) { ir |= a[i] == 0x33; tof |= a[i] == 0x29; }
  listAddresses(list, sizeof(list), a, n);
  if (ir && tof) report(TI_I2C0, TV_PASS, 0, "熱像、ToF 都有回應：%s", list);
  else if (n) report(TI_I2C0, TV_FAIL, 0, "%s沒有回應；找到：%s", ir ? "ToF（0x29）" : tof ? "熱像（0x33）" : "熱像、ToF 都", list);
  else report(TI_I2C0, TV_FAIL, 0, "都沒有回應。上次量到 SDA %s、SCL %s。用線路監看找接觸不良", LINE_TEXT[lineSda], LINE_TEXT[lineScl]);
  return ir && tof;
}

static bool testI2c1() {                         // I2C1 只有 loop() 在用，可以停下來量線
  Wire1.end();
  LineState sda = checkLine(SDA1_PIN), scl = checkLine(SCL1_PIN);
  if (sda != LINE_PULLED_UP || scl != LINE_PULLED_UP) {
    i2c1Begin();
    report(TI_I2C1, TV_FAIL, 0, "SDA(GPIO %u) %s、SCL(GPIO %u) %s", SDA1_PIN, LINE_TEXT[sda], SCL1_PIN, LINE_TEXT[scl]);
    return false;
  }
  i2c1Begin();
  bool gauge = ping(Wire1, 0x36), oled = ping(Wire1, 0x3C);
  if (gauge || oled) {
    report(TI_I2C1, TV_PASS, 0, "線路正常。電量計%s、OLED %s", gauge ? "有回應" : "沒回應", oled ? "有回應" : "沒回應");
    return true;
  }
  Wire1.end();                                   // 都沒回應：試試看是不是兩條線接反
  Wire1.begin(SCL1_PIN, SDA1_PIN, 100000);
  Wire1.setTimeOut(50);
  bool swapped = ping(Wire1, 0x36) || ping(Wire1, 0x3C);
  Wire1.end();
  i2c1Begin();
  report(TI_I2C1, TV_FAIL, 0, "%s", swapped ? "SDA 和 SCL 接反了，對調後有回應" : "線路有上拉，但電量計和 OLED 都沒回應：檢查電池、SDA、SCL、GND");
  return false;
}

static bool testThermal(const Counts& now) {
  uint32_t frames = now.irFrames - from.irFrames, errors = now.irErrors - from.irErrors;
  Temp t;
  bool wanted;
  { GloveGuard g; t = glove.temp(); wanted = glove.thermalWanted(); }
  if (!wanted) { report(TI_THERMAL, TV_FAIL, 0, "低電量時刻意關閉"); return false; }
  if (!frames) { report(TI_THERMAL, TV_FAIL, 0, "1 秒內沒有畫面，讀取錯誤 %lu 次", (unsigned long)errors); return false; }
  bool ok = frames >= 5 && errors == 0 && thermalBad <= 4 && t.hot != TEMP_INVALID;   // Melexis 規格允許最多 4 個壞點
  report(TI_THERMAL, ok ? TV_PASS : TV_FAIL, (uint16_t)frames, "最低 %.1f、平均 %.1f、最高 %.1f °C；%lu 幀/秒，錯誤 %lu，異常像素 %u",
         t.cold / 100.0f, (float)thermalAvg, t.hot / 100.0f, (unsigned long)frames, (unsigned long)errors, (unsigned)thermalBad);
  return ok;
}

static bool testTof(const Counts& now) {
  uint32_t frames = now.tofFrames - from.tofFrames, errors = now.tofErrors - from.tofErrors;
  Nav n;
  { GloveGuard g; n = glove.nav(); }
  if (!frames) { report(TI_TOF, TV_FAIL, 0, "1 秒內沒有資料，讀取錯誤 %lu 次", (unsigned long)errors); return false; }
  bool ok = frames >= 10 && errors == 0;
  if (tofValid && n.mm != DIST_NONE)
    report(TI_TOF, ok ? TV_PASS : TV_FAIL, (uint16_t)frames, "最近 %u mm，有效區塊 %u/64；%lu 幀/秒，錯誤 %lu", n.mm, (unsigned)tofValid,
           (unsigned long)frames, (unsigned long)errors);
  else
    report(TI_TOF, ok ? TV_CHECK : TV_FAIL, (uint16_t)frames, "%lu 幀/秒，錯誤 %lu，但沒有目標：前方 1 m 內放東西再測一次", (unsigned long)frames,
           (unsigned long)errors);
  return ok;
}

static bool testBattery() {
  batteryTick();
  uint16_t mv;
  uint8_t pct;
  { GloveGuard g; mv = glove.battMv(); pct = glove.battPct(); }
  uint16_t raw = 0, version = 0;
  bool there = gaugeRead(0x08, &version);
  if (!there) { report(TI_BATTERY, TV_FAIL, 0, "電量計（0x36）沒有回應。它靠電池供電，先確認電池有接"); return false; }
  if (!mv) {
    gaugeRead(0x02, &raw);
    report(TI_BATTERY, TV_FAIL, 0, "電量計有回應，但電壓不合理（%.2f V，晶片版本 0x%04X）：檢查電池接頭", raw * 78.125e-6f, version);
    return false;
  }
  bool ok = mv > 3000 && mv < 4300;
  report(TI_BATTERY, ok ? TV_PASS : TV_FAIL, mv, "%.2f V、%u%%（晶片版本 0x%04X）；充電板 USB %s、%s（後兩項要接線 36、37）", mv / 1000.0f, pct,
         version, digitalRead(PGOOD_PIN) ? "沒插" : "有插", digitalRead(CHG_PIN) ? "沒在充電" : "充電中");
  return ok;
}

static bool testOled() {
  bool ok = oledTest();
  if (ok) report(TI_OLED, TV_CHECK, 0, "已顯示測試畫面 5 秒：看外框四邊是否完整");
  else report(TI_OLED, TV_FAIL, 0, "0x3C 沒有回應");
  return ok;
}

static bool testXiao(const Counts& now) {
  XiaoInfo x;
  bool alive;
  { GloveGuard g; alive = glove.xiaoAlive(); x = glove.xiao(); }
  if (!alive) { report(TI_XIAO, TV_FAIL, 0, "收不到 XIAO：確認它有電、已燒 vision 韌體、TX／RX 沒接反"); return false; }
  uint16_t here = (uint16_t)(now.crcHere - from.crcHere), there = (uint16_t)(now.crcXiao - from.crcXiao);
  bool back = x.flags & XF_SENSOR_ALIVE, ok = back && !here && !there;
  report(TI_XIAO, ok ? TV_PASS : TV_FAIL, 0, "XIAO→DevKit 正常、DevKit→XIAO %s；1 秒內 CRC 錯誤 %u／%u；韌體 %u.%u.%u", back ? "正常" : "不通", here, there,
         x.fw[0], x.fw[1], x.fw[2]);
  return ok;
}

static bool testCamera() {
  XiaoInfo x;
  bool alive;
  { GloveGuard g; alive = glove.xiaoAlive(); x = glove.xiao(); }
  bool ok = alive && (x.flags & XF_CAM_OK);
  if (!alive) report(TI_CAMERA, TV_FAIL, 0, "收不到 XIAO，無法檢查");
  else if (!ok) report(TI_CAMERA, TV_FAIL, 0, "XIAO 說相機沒有影像：檢查相機排線與擴充板");
  else report(TI_CAMERA, TV_PASS, x.fps, "相機正常；目前送出 %u 幀/秒，Wi-Fi 訊號 %d dBm", x.fps, x.rssi);
  return ok;
}

// ------------------------------------------------------------------ 線路監看（原本的 line_watch）
// 每 1 ms 量一次感測頭的 SDA、SCL，搖線時找出斷線、短路到地或碰到 3V3 的位置。期間感測器停讀，所以沒有危險警示；時間到會自動恢復。
static std::atomic<bool> watching{false}, watchStop{false};
static uint32_t watchMs = 0;
static bool watchFromPhone = false;

static LineState peek(uint8_t pin) {
  pinMode(pin, INPUT_PULLDOWN);
  delayMicroseconds(150);
  if (digitalRead(pin)) { pinMode(pin, INPUT); return stuckHigh(pin) ? LINE_STUCK_HIGH : LINE_PULLED_UP; }
  pinMode(pin, INPUT_PULLUP);
  delayMicroseconds(150);
  bool open = digitalRead(pin);
  pinMode(pin, INPUT);
  return open ? LINE_OPEN : LINE_LOW;
}

static const char* seenText(uint8_t seen) {      // 監看期間出現過哪些異常，bit = LineState
  static const char* const T[8] = {"", "，低", "，碰 3V3", "，低、碰 3V3", "，斷線", "，低、斷線", "，碰 3V3、斷線", "，低、碰 3V3、斷線"};
  return T[(seen >> LINE_LOW & 1) | (seen >> LINE_STUCK_HIGH & 1) << 1 | (seen >> LINE_OPEN & 1) << 2];
}

static uint32_t millivolts(uint8_t pin) {        // 不拉的時候：正常約 3300，直接短路到地接近 0
  pinMode(pin, INPUT);
  analogReadMilliVolts(pin);                     // 第一次會切換成類比腳
  delay(2);
  uint32_t v = 0;
  for (int k = 0; k < 16; k++) v += analogReadMilliVolts(pin);
  pinMode(pin, INPUT);
  return v / 16;
}

static void watchTask(void*) {
  static const uint8_t PIN[2] = {SDA0_PIN, SCL0_PIN};
  bool allowed;
  { GloveGuard g; allowed = glove.setService(millis(), true); }
  if (!allowed || !sensorsPark(12000)) {         // ToF 載入韌體最久約 10 秒，要等它做完
    if (allowed) { GloveGuard g; glove.setService(millis(), false); }
    report(TI_WIRES, TV_REJECTED, 0, "%s", allowed ? "感測器還在初始化，稍後再試" : "還在開機或正在做震動預實驗");
    watching = false;
    vTaskDelete(nullptr);
  }

  uint32_t breaks[2] = {}, badMs[2] = {}, badAt[2] = {}, volts[2];
  uint8_t seen[2] = {};
  LineState last[2] = {LINE_PULLED_UP, LINE_PULLED_UP};
  for (int i = 0; i < 2; i++) volts[i] = millivolts(PIN[i]);
  uint32_t t0 = millis(), saidAt = 0, before = t0;
  const char* why = "時間到";
  for (;;) {
    vTaskDelay(1);
    uint32_t now = millis(), dt = now - before;
    before = now;
    if (now - t0 >= watchMs) break;
    if (watchStop) { why = "已停止"; break; }
    if (watchFromPhone) {
      GloveGuard g;
      if (!glove.connected()) { why = "手機斷線"; break; }
    }
    bool changed = false;
    for (int i = 0; i < 2; i++) {
      LineState s = peek(PIN[i]);
      if (s != LINE_PULLED_UP) {
        badMs[i] += dt;
        seen[i] |= (uint8_t)(1 << s);
        badAt[i] = now;
        if (last[i] == LINE_PULLED_UP) {
          breaks[i]++;
          GloveGuard g;
          glove.beep(now, 60);
        }
      }
      changed |= s != last[i];
      last[i] = s;
    }
    bool red = badAt[0] && now - badAt[0] < 300, blue = badAt[1] && now - badAt[1] < 300;   // 很短的斷線也要看得到
    ledHold(red || blue ? (red ? 0x280000 : 0) | (blue ? 0x28 : 0) : 0x002800, 1000);
    if (now - saidAt >= (changed ? 100 : 500)) {
      saidAt = now;
      report(TI_WIRES, TV_RUNNING, (uint16_t)(last[0] | last[1] << 8), "SDA %s，斷 %lu 次；SCL %s，斷 %lu 次；剩 %lu 秒", LINE_TEXT[last[0]],
             (unsigned long)breaks[0], LINE_TEXT[last[1]], (unsigned long)breaks[1], (unsigned long)((watchMs - (now - t0)) / 1000));
    }
  }

  ledHold(0, 0);
  uint32_t ir = thermalStats.frames, tof = tofStats.frames;
  bool resumed = sensorsResume();
  for (uint32_t t = millis(); resumed && millis() - t < 3000 && (thermalStats.frames == ir || tofStats.frames == tof);) vTaskDelay(20);
  { GloveGuard g; glove.setService(millis(), false); }
  bool ok = !breaks[0] && !breaks[1] && last[0] == LINE_PULLED_UP && last[1] == LINE_PULLED_UP;
  report(TI_WIRES, ok ? TV_PASS : TV_FAIL, (uint16_t)(last[0] | last[1] << 8),
         "%s。SDA 異常 %lu 次共 %lu ms（%lu mV%s）；SCL 異常 %lu 次共 %lu ms（%lu mV%s）%s", why, (unsigned long)breaks[0], (unsigned long)badMs[0],
         (unsigned long)volts[0], seenText(seen[0]), (unsigned long)breaks[1], (unsigned long)badMs[1], (unsigned long)volts[1], seenText(seen[1]),
         resumed ? "" : "。有線碰到 3V3，感測器先不啟動");
  watching = false;
  vTaskDelete(nullptr);
}

static void startWatch(const TestRequest& r) {
  if (watching) { report(TI_WIRES, TV_REJECTED, 0, "已經在監看"); return; }
  watchMs = r.ms ? constrain((uint32_t)r.ms, 5000u, 65000u) : 60000;
  watchFromPhone = r.fromPhone;
  watchStop = false;
  watching = true;
  if (xTaskCreatePinnedToCore(watchTask, "wires", 6144, nullptr, 2, nullptr, 0) == pdPASS) return;
  watching = false;
  report(TI_WIRES, TV_REJECTED, 0, "記憶體不足");
}

// ------------------------------------------------------------------ 分派
static void begin(uint32_t now, uint16_t items, bool everything) {
  if (!todo) { from = countsNow(); fromAt = now; passed = failed = 0; all = false; }
  todo |= items;
  all |= everything;
}

static void accept(uint32_t now, const TestRequest& r) {
  static const uint32_t COLOR[] = {0, 0x280000, 0x002800, 0x000028};
  if (r.item == TI_STOP) {
    todo = 0;
    all = false;
    watchStop = true;
    ledHold(0, 0);
  } else if (r.item >= TI_ALL && r.item <= TI_CAMERA) {
    if (watching) { report(r.item, TV_REJECTED, 0, "線路監看中，先按停止"); return; }
    if (r.item == TI_ALL) begin(now, (1u << (TI_CAMERA + 1)) - (1u << TI_I2C0), true);
    else begin(now, (uint16_t)(1u << r.item), false);
  } else if (r.item == TI_LED) {
    uint8_t c = r.arg < 4 ? r.arg : 0;
    ledHold(COLOR[c], c ? 5000 : 0);
    report(TI_LED, TV_CHECK, c, c ? "DevKit 上的燈會亮指定顏色 5 秒" : "恢復成狀態燈");
  } else if (r.item == TI_WIRES) {
    startWatch(r);
  } else {
    report(r.item, TV_REJECTED, 0, "這個韌體沒有這個測試項目");
  }
}

void selftestTick(uint32_t now) {
  TestRequest r;
  bool got;
  { GloveGuard g; got = glove.takeTest(&r); }
  if (got) { accept(now, r); return; }
  if (!todo) return;

  const uint16_t timed = 1 << TI_THERMAL | 1 << TI_TOF | 1 << TI_XIAO;   // 要累積 1 秒才知道結果
  uint16_t ready = now - fromAt >= 1000 ? todo : (uint16_t)(todo & ~timed);
  if (!ready) return;
  uint8_t item = (uint8_t)__builtin_ctz(ready);
  Counts c = countsNow();
  bool ok = false;
  switch (item) {
    case TI_I2C0: ok = testI2c0(); break;
    case TI_I2C1: ok = testI2c1(); break;
    case TI_THERMAL: ok = testThermal(c); break;
    case TI_TOF: ok = testTof(c); break;
    case TI_BATTERY: ok = testBattery(); break;
    case TI_OLED: ok = testOled(); break;
    case TI_XIAO: ok = testXiao(c); break;
    case TI_CAMERA: ok = testCamera(); break;
  }
  if (ok) passed++; else failed++;
  todo &= (uint16_t)~(1u << item);
  if (!todo && all) {
    all = false;
    report(TI_ALL, failed ? TV_FAIL : TV_PASS, (uint16_t)failed, "檢查完成：%d 項有回應、%d 項異常", passed, failed);
  }
}
