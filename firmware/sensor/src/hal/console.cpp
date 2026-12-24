// 序列埠指令：沒有手機和 XIAO 時，用這裡操作與檢查（115200，兩個 USB 孔都可以）
#include "board.h"

using namespace ts;

volatile SimMode simMode = SIM_OFF;

static const char* PARAM_NAME[PARAM_SAVED + 1] = {"", "hot", "hot2", "cold", "thyst", "dist", "dhyst", "conf", "mask", "max", "buzzer"};

static const char* patternName(const Phrase& p) {
  switch (p.pattern) {
    case PAT_NAV: return "輔助抓取";
    case PAT_UNKNOWN_OBJECT: return "輔助抓取（近物，未經視覺確認）";
    case PAT_TEMP: return "持續報溫度";
    case PAT_MODE_CONFIRM: return p.detail == N_MODE_ON ? "功能開啟" : "功能關閉";
    case PAT_LINK_DEGRADED: return "尖銳物辨識目前不可用";
    case PAT_BATT_STAGE: return "電量不足";
    case PAT_SHUTDOWN_IMMINENT: return "即將關機";
    case PAT_ALERT_CLEARED: return "解除";
    case PAT_SYSTEM_FAULT: return "感測器異常";
    case PAT_DANGER: {
      static const char* k[] = {"", "尖銳物", "高溫", "高溫（強）", "低溫", "距離太近"};
      return k[p.detail];
    }
    default: return "無";
  }
}

// ------------------------------------------------------------------ 模擬 XIAO 與手機
void simTick(uint32_t now) {
  static uint32_t hbAt = 0, visAt = 0;
  static uint8_t seqX = 0, seqP = 0;
  SimMode m = simMode;
  if (m == SIM_OFF) return;
  uint8_t b[40], p[18] = {};
  if (now - hbAt >= 200) {
    hbAt = now;
    p[0] = PROTO_VERSION;
    p[1] = XF_PHONE_CTRL | XF_CAM_OK | XF_SENSOR_ALIVE;
    put32(p + 4, now);
    glove.onUart(now, b, encodePacket(b, T_HB_XIAO, seqX++, p, 18));
  }
  if (now - visAt >= 100) {
    visAt = now;
    memset(p, 0, sizeof(p));
    if (m == SIM_SHARP) { p[8] = 1; p[9] = HAZ_BLADE; p[10] = 230; p[11] = p[12] = 128; p[13] = p[14] = 40; }
    glove.onUart(now, b, encodePacket(b, T_VISION_RESULT, seqP++, p, m == SIM_SHARP ? 15 : 9));
  }
}

// ------------------------------------------------------------------ 狀態改變時印一行
void announceTick() {
  static uint16_t shown = 0xFFFF;
  static uint32_t errors = 0;
  uint32_t e;
  Phrase cur;
  uint16_t mm;
  float hot;
  {
    GloveGuard g;
    e = glove.errors();
    cur = glove.arbiter().current();
    mm = cur.pattern == PAT_DANGER && cur.detail == ALERT_SHARP ? glove.nav().anyMm : glove.nav().mm;
    hot = glove.temp().hot / 100.0f;
  }
  uint16_t key = cur.prio <= 2 ? (uint16_t)(cur.pattern << 8 | cur.detail) : 0;   // 常態回饋太頻繁，不印
  if (key != shown) {
    if (key) outf("# %.2f 秒 震動 P%u：%s（距離 %d mm、最高 %.1f °C）", millis() / 1000.0, cur.prio, patternName(cur), mm == DIST_NONE ? -1 : mm, hot);
    shown = key;
  }
  const uint32_t sensors = ERR_TOF | ERR_THERMAL;
  if ((e ^ errors) & sensors)
    outf("# %.2f 秒 感測器：ToF %s、熱像 %s", millis() / 1000.0, e & ERR_TOF ? "異常" : "正常", e & ERR_THERMAL ? "異常" : "正常");
  errors = e;
}

// ------------------------------------------------------------------ 硬體測試：指令與結果
// 結果格式沿用原本的 bb_test，測試面板.html 可以直接看：@R 項目 PASS|FAIL|INFO 說明、@M 馬達 強度、@DONE
struct TestName { uint8_t item; const char *cmd, *key; };
static const TestName TESTS[] = {
  {TI_ALL, "all", "all"}, {TI_I2C0, "scan", "pull0"}, {TI_I2C1, "i2c1", "pull1"}, {TI_THERMAL, "mlx", "mlx"}, {TI_TOF, "tof", "tof"},
  {TI_BATTERY, "bat", "bat"}, {TI_OLED, "oled", "oled"}, {TI_XIAO, "uart", "uart"}, {TI_CAMERA, "cam", "cam"},
  {TI_MOTOR, "m", "motors"}, {TI_MOTOR_SEQ, "seq", "motors"}, {TI_MOTOR_RAMP, "ramp", "motors"}, {TI_BUZZER, "buz", "buzzer"}, {TI_LED, "led", "led"},
  {TI_WIRES, "watch", "wires"}, {TI_STOP, "stop", "stop"},
};

static bool testCommand(uint32_t now, const char* cmd, const char* arg) {
  for (const TestName& t : TESTS) {
    if (strcmp(cmd, t.cmd)) continue;
    int a = 0, b = 0, c = 0;
    if (arg) sscanf(arg, "%d %d %d", &a, &b, &c);
    TestRequest r;
    r.item = t.item;
    switch (t.item) {
      case TI_MOTOR:
        r.arg = (uint8_t)constrain(a, 0, 255);
        r.value = (uint8_t)constrain(b, 0, 255);
        r.ms = (uint16_t)constrain(c, 0, 5000);
        break;
      case TI_MOTOR_RAMP: r.arg = (uint8_t)constrain(a, 0, 255); break;
      case TI_BUZZER: r.ms = (uint16_t)constrain(a, 0, 2000); break;
      case TI_LED: r.arg = !arg ? 0 : *arg == 'r' ? 1 : *arg == 'g' ? 2 : *arg == 'b' ? 3 : 0; break;
      case TI_WIRES: r.ms = (uint16_t)(constrain(a, 0, 60) * 1000); break;
    }
    GloveGuard g;
    glove.runTest(now, r);
    return true;
  }
  return false;
}

static void printReports() {
  for (;;) {
    TestReport r;
    { GloveGuard g; if (!glove.takeReport(&r)) return; }
    const char* key = "?";
    for (const TestName& t : TESTS) if (t.item == r.item) key = t.key;
    bool motor = r.item >= TI_MOTOR && r.item <= TI_MOTOR_RAMP;
    if (motor && r.verdict == TV_RUNNING) { outf("@M %u %u", r.value >> 8, r.value & 0xFF); continue; }
    if (motor) outLine("@M 0 0");
    if (r.item == TI_ALL) outf("@DONE %s", r.text);
    else if (r.verdict == TV_REJECTED) outf("# %s 沒有執行：%s", key, r.text);
    else if (r.verdict == TV_RUNNING || r.verdict == TV_STOPPED) outf("# %s", r.text);
    else outf("@R %s %s %s", key, r.verdict == TV_PASS ? "PASS" : r.verdict == TV_FAIL ? "FAIL" : "INFO", r.text);
  }
}

// ------------------------------------------------------------------ 指令
static void printStatus() {
  static const char* life[] = {"初始化", "校正", "待命", "運作", "低電量", "異常", "測試"};
  static const char side[][4] = {"左", "中", "右"};
  Nav n; Temp t; Phrase cur; uint32_t e; uint8_t f, cap, pct; uint16_t mv; Lifecycle lc; bool conn, vis;
  {
    GloveGuard g;
    n = glove.nav(); t = glove.temp(); cur = glove.arbiter().current(); e = glove.errors(); f = glove.features();
    cap = glove.dutyCap(); pct = glove.battPct(); mv = glove.battMv(); lc = glove.lifecycle(); conn = glove.connected(); vis = glove.visionOk();
  }
  outf("# 韌體 %u.%u.%u，開機 %lu 秒，狀態：%s，錯誤旗標 0x%03lX", FW_MAJOR, FW_MINOR, FW_PATCH, (unsigned long)(millis() / 1000), life[lc], (unsigned long)e);
  outf("# 開關：尖銳物 %s、熱像 %s、輔助抓取 %s；手機 %s、視覺 %s", f & FEAT_SHARP ? "開" : "關", f & FEAT_THERMAL ? "開" : "關",
       f & FEAT_GRASP ? "開" : "關", conn ? "已連線" : "未連線", vis ? "可用" : "不可用");
  if (n.mm == DIST_NONE) outLine("# 距離：沒有目標");
  else outf("# 距離：%u mm，%s", n.mm, side[n.side]);
  if (t.hot == TEMP_INVALID) outLine("# 溫度：沒有資料");
  else outf("# 溫度：最高 %.1f °C（%s）、最低 %.1f °C", t.hot / 100.0f, side[t.hotSide], t.cold / 100.0f);
  if (pct == 255) outf("# 電量：未知，馬達上限 %u/255", cap);
  else outf("# 電量：%u%%、%.2f V，馬達上限 %u/255", pct, mv / 1000.0f, cap);
  outf("# 正在播：%s", patternName(cur));
  if (e & (ERR_TOF | ERR_THERMAL))
    outf("# 感測器線路（最近一次量）：SDA(GPIO %u) %s、SCL(GPIO %u) %s", SDA0_PIN, LINE_TEXT[lineSda], SCL0_PIN, LINE_TEXT[lineScl]);
}

// @S 給自動測試用：開機秒數、兩顆感測器的 幀數 錯誤數 初始化次數 最長間隔、控制迴圈最慢、丟棄封包、剩餘記憶體
static void printStats() {
  outf("@S %lu tof %lu %lu %lu %lu mlx %lu %lu %lu %lu tick %lu drop %lu heap %lu", (unsigned long)(millis() / 1000),
       (unsigned long)tofStats.frames, (unsigned long)tofStats.errors, (unsigned long)tofStats.inits, (unsigned long)tofStats.worstMs,
       (unsigned long)thermalStats.frames, (unsigned long)thermalStats.errors, (unsigned long)thermalStats.inits, (unsigned long)thermalStats.worstMs,
       (unsigned long)worstTickUs, (unsigned long)txDropped, (unsigned long)ESP.getFreeHeap());
}

static void printParams() {
  for (uint8_t id = 1; id <= PARAM_SAVED; id++) {
    int32_t v;
    { GloveGuard g; v = glove.params[id]; }
    outf("# %-6s = %ld", PARAM_NAME[id], (long)v);
  }
  outLine("# 溫度單位是 0.01 °C（5000 = 50 °C），距離單位是 mm");
}

static void printHelp() {
  outLine("# status 目前狀態 | stats 讀取統計 | params 看設定 | set <名稱> <數值>");
  outLine("# feat <0-7> 功能開關：尖銳物 1 + 熱像 2 + 輔助抓取 4");
  outLine("# sim <off|clear|sharp> 假裝手機：未連線 | 已連線沒看到東西 | 一直看到刀片");
  outLine("# dist on/off、therm on/off 送出原始畫面（測試面板可看）");
  outLine("# 硬體測試：all 全部檢查 | scan、i2c1、mlx、tof、bat、oled、uart、cam 單項 | stop 停止");
  outLine("# m <編號> [強度] [毫秒] 震一顆（2 後、4 左、5 前、6 右、0 全部；強度沒寫或 0 = 設定的強度） | seq 依序震 | ramp <編號> 強度遞增 | buz [毫秒] | led r/g/b/off");
  outLine("# watch [秒] 線路監看：搖感測頭的線找接觸不良，期間沒有危險警示，最久 60 秒");
}

static void handle(char* c) {
  char* arg = strchr(c, ' ');
  if (arg) *arg++ = 0;
  uint32_t now = millis();
  if (testCommand(now, c, arg)) return;
  if (!strcmp(c, "status") || !strcmp(c, "info")) printStatus();
  else if (!strcmp(c, "stats")) printStats();
  else if (!strcmp(c, "params")) printParams();
  else if (!strcmp(c, "help")) printHelp();
  else if (!strcmp(c, "feat") && arg) {
    { GloveGuard g; glove.setFeatures(now, (uint8_t)constrain(atoi(arg), 0, 255), SRC_PHONE); }
    printStatus();
  } else if (!strcmp(c, "sim") && arg) {
    simMode = !strcmp(arg, "sharp") ? SIM_SHARP : !strcmp(arg, "clear") ? SIM_CLEAR : SIM_OFF;
    outf("# 模擬手機：%s", simMode == SIM_SHARP ? "一直看到刀片" : simMode == SIM_CLEAR ? "已連線，沒看到東西" : "關");
  } else if (!strcmp(c, "dist") && arg) streamTof = !strcmp(arg, "on");
  else if (!strcmp(c, "therm") && arg) streamThermal = !strcmp(arg, "on");
  else if (!strcmp(c, "set") && arg && strchr(arg, ' ')) {
    char* val = strchr(arg, ' ');
    *val++ = 0;
    for (uint8_t id = 1; id <= PARAM_SAVED; id++) {
      if (strcmp(arg, PARAM_NAME[id])) continue;
      static const char* res[] = {"已設定", "超出範圍，改用", "", "", "不允許，維持"};
      ParamResult r;
      int32_t v;
      { GloveGuard g; r = glove.setParam(now, id, atol(val)); v = glove.params[id]; }
      outf("# %s %s %ld", arg, res[r], (long)v);
      return;
    }
    outf("# 沒有這個設定：%s（params 看清單）", arg);
  } else if (*c) outf("# 不認識的指令：%s（help 看清單）", c);
}

static void poll(Stream& in, char* buf, size_t& n) {
  while (in.available()) {
    char ch = (char)in.read();
    if (ch == '\n' || ch == '\r') {
      buf[n] = 0;
      n = 0;
      handle(buf);
    } else if (n < 47) buf[n++] = ch;
  }
}

void consoleTick() {
  static char a[48], b[48];
  static size_t na = 0, nb = 0;
  poll(Serial, a, na);
  poll(Serial0, b, nb);
  printReports();
}
