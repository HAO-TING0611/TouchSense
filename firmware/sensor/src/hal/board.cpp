#include "board.h"
#include <Preferences.h>
#include <U8g2lib.h>
#include <Wire.h>
#include "touchsense_logo.h"

using namespace ts;

// ------------------------------------------------------------------ 文字輸出
void outLine(const char* s) {
  static std::mutex m;
  std::lock_guard<std::mutex> hold(m);
  if (Serial) { Serial.print(s); Serial.write('\n'); }
  Serial0.print(s);
  Serial0.write('\n');
}

void outf(const char* fmt, ...) {
  char b[256];
  va_list ap;
  va_start(ap, fmt);
  vsnprintf(b, sizeof(b), fmt, ap);
  va_end(ap);
  outLine(b);
}

// ------------------------------------------------------------------ 馬達與蜂鳴器
void motorsBegin() {
  pinMode(BUZZER_PIN, OUTPUT);
  digitalWrite(BUZZER_PIN, LOW);
  for (uint8_t pin : MOTOR_PIN) {
    ledcAttach(pin, MOTOR_PWM_HZ, 8);
    ledcWrite(pin, 0);
  }
}

void motorsWrite(const Output& o) {
  static Output last = {};
  for (int i = 0; i < 6; i++)
    if (o.duty[i] != last.duty[i]) ledcWrite(MOTOR_PIN[i], o.duty[i]);
  if (o.buzzer != last.buzzer) digitalWrite(BUZZER_PIN, o.buzzer);
  last = o;
}

// ------------------------------------------------------------------ 設定保存（NVS）
static Preferences prefs;
bool oledSeen = false;

static const char* key(uint8_t id) {
  static char k[8];
  snprintf(k, sizeof(k), "p%02X", id);
  return k;
}

void settingsLoad() {
  bool ok = prefs.begin("glove", false);
  // 跑兩輪：兩個高溫門檻互相限制，第一輪可能因為順序而被拒絕
  for (int pass = 0; pass < 2 && ok; pass++)
    for (uint8_t id = 1; id <= PARAM_SAVED; id++)
      if (prefs.isKey(key(id))) glove.params.set(id, prefs.getInt(key(id)));
  oledSeen = prefs.getBool("oled");
  glove.params.dirty = false;
  glove.setError(ERR_NVS, !ok);
}

static void settingsSave() {
  bool ok = true;
  for (uint8_t id = 1; id <= PARAM_SAVED; id++) {
    int32_t v;
    { GloveGuard g; v = glove.params[id]; }
    if (!prefs.isKey(key(id)) || prefs.getInt(key(id)) != v) ok &= prefs.putInt(key(id), v) == 4;
  }
  GloveGuard g;
  glove.setError(ERR_NVS, !ok);
}

// ------------------------------------------------------------------ 電量
// 直接讀暫存器。Adafruit 的 begin() 會檢查晶片版本並重設晶片，實測這塊 #5580 有回應卻過不了 begin()；
// 重設也會讓晶片重新估算電量，所以不用它
bool gaugeRead(uint8_t reg, uint16_t* out) {
  Wire1.beginTransmission(0x36);
  Wire1.write(reg);
  if (Wire1.endTransmission(false) != 0 || Wire1.requestFrom((uint8_t)0x36, (uint8_t)2) != 2) return false;
  uint16_t hi = Wire1.read();
  *out = (uint16_t)(hi << 8 | Wire1.read());
  return true;
}

void batteryTick() {
  uint16_t raw = 0, soc = 0;
  bool ok = gaugeRead(0x02, &raw) && gaugeRead(0x04, &soc);      // VCELL：78.125 µV/位元；SOC：1/256 %
  float v = raw * 78.125e-6f, pct = soc / 256.0f;
  bool gaugeOk = ok && v > 2.5f && v < 4.5f;                     // 拔線時會讀到 0 或全 1
  uint8_t power = (uint8_t)((digitalRead(CHG_PIN) ? 0 : PWR_CHARGING) | (digitalRead(PGOOD_PIN) ? 0 : PWR_USB_PRESENT));
  GloveGuard g;
  glove.onBattery(gaugeOk, (uint16_t)(v * 1000), (uint8_t)constrain(pct, 0.0f, 100.0f), power);
}

// ------------------------------------------------------------------ OLED
// U8g2 內建的 2ND_HW_I2C 在 ESP32 上不會啟用，所以自己接 Wire1
static uint8_t oledByte(u8x8_t* u, uint8_t msg, uint8_t n, void* data) {
  switch (msg) {
    case U8X8_MSG_BYTE_SEND: Wire1.write((uint8_t*)data, n); break;
    case U8X8_MSG_BYTE_START_TRANSFER: Wire1.beginTransmission(u8x8_GetI2CAddress(u) >> 1); break;
    case U8X8_MSG_BYTE_END_TRANSFER: return Wire1.endTransmission() == 0;
  }
  return 1;
}
class OledOnWire1 : public U8G2 {
 public:
  OledOnWire1() { u8g2_Setup_sh1106_i2c_128x64_noname_f(&u8g2, U8G2_R0, oledByte, u8x8_gpio_and_delay_arduino); }
};
static OledOnWire1 oled;
static bool oledOk = false;
static uint32_t oledHoldAt = 0, oledHoldMs = 0;  // 開機或測試畫面開始的時間（0 = 沒有在顯示）與停留多久

static void oledHold(uint32_t ms) {
  oledHoldAt = millis() | 1;
  oledHoldMs = ms;
}

static bool oledReady() {
  bool there = ping(Wire1, 0x3C);
  if (there && !oledOk) {
    oled.setI2CAddress(0x3C << 1);
    oled.begin();
    oled.setFont(u8g2_font_6x12_tr);
    if (!oledSeen) prefs.putBool("oled", true);  // 只寫這一次：之後重新開機，螢幕沒回應就是壞了
    oledSeen = true;
  }
  return oledOk = there;
}

void oledSplash() {
  if (!oledReady()) return;
  oled.clearBuffer();
  oled.drawXBMP(0, 0, 128, 64, touchsense_logo);
  oled.sendBuffer();
  oledHold(2000);
}

bool oledTest() {
  oledOk = false;                                // 重新初始化，才測得到中途換過或重插的螢幕
  if (!oledReady()) return false;
  oled.clearBuffer();
  oled.drawFrame(0, 0, 128, 64);
  oled.drawStr(34, 28, "TouchSense");
  oled.drawStr(28, 46, "OLED TEST OK");
  oled.sendBuffer();
  oledHold(5000);
  return true;
}

static void oledTick() {
  bool there = oledReady();
  char l[5][24];
  {
    GloveGuard g;
    glove.setError(ERR_OLED, !there && oledSeen);
    uint8_t f = glove.features();
    const Nav& n = glove.nav();
    snprintf(l[0], 24, "Sharp%c Heat%c Grab%c", f & FEAT_SHARP ? '+' : '-', f & FEAT_THERMAL ? '+' : '-', f & FEAT_GRASP ? '+' : '-');
    if (n.mm == DIST_NONE) snprintf(l[1], 24, "Dist --");
    else snprintf(l[1], 24, "Dist %u.%u cm %c", n.mm / 10, n.mm % 10, "LMR"[n.side]);
    if (glove.temp().hot == TEMP_INVALID) snprintf(l[2], 24, "Temp --");
    else snprintf(l[2], 24, "Temp %.1f C", glove.temp().hot / 100.0f);
    if (glove.battPct() == 255) snprintf(l[3], 24, "Batt --");
    else snprintf(l[3], 24, "Batt %u%% %.2fV", glove.battPct(), glove.battMv() / 1000.0f);
    if (glove.muted()) snprintf(l[4], 24, "BATT EMPTY: NO ALERTS");
    else if (glove.errors() & (ERR_TOF | ERR_THERMAL)) snprintf(l[4], 24, "SENSOR ERROR");
    else snprintf(l[4], 24, "%s", glove.alerts() ? "!! DANGER !!" : glove.connected() ? "Phone OK" : "No phone");
  }
  if (!there) return;
  if (oledHoldAt && millis() - oledHoldAt < oledHoldMs) return;
  oledHoldAt = 0;
  oled.clearBuffer();
  for (int i = 0; i < 5; i++) oled.drawStr(0, 11 + i * 12, l[i]);
  oled.sendBuffer();
}

// ------------------------------------------------------------------ 狀態燈
// 板載 RGB：黃 開機、紅 感測器異常、紅色慢閃 電量低、紫 警示、藍 手機已連線、綠 正常。電量用完、不再警示時只有紅色慢閃。
// 主板 D8、D9（麵包板版沒有）：綠 正常運作，紅 感測器異常或電量用完
static volatile uint32_t holdColor = 0, holdAt = 0, holdMs = 0;

void ledHold(uint32_t rgb, uint32_t ms) {
  holdMs = 0;
  holdColor = rgb;
  holdAt = millis();
  holdMs = ms;
}

static void ledTick() {
  static uint32_t shown = 0xFFFFFFFF;
  const uint32_t blink = millis() / 1000 % 2 ? 0x280000 : 0;
  uint32_t c;
  bool starting, bad;
  {
    GloveGuard g;
    const bool fault = glove.errors() & (ERR_TOF | ERR_THERMAL), muted = glove.muted();
    starting = glove.lifecycle() == LC_INIT;
    bad = fault || muted;
    c = starting ? 0x181000 : muted ? blink : fault ? 0x280000 : glove.alerts() ? 0x200020
        : glove.battStage() != BATT_NORMAL ? blink : glove.connected() ? 0x000028 : 0x001800;
  }
  digitalWrite(GREEN_PIN, !starting && !bad);
  digitalWrite(RED_PIN, bad);
  if (holdMs && millis() - holdAt < holdMs) c = holdColor;
  if (c != shown) rgbLedWrite(LED_PIN, (uint8_t)(c >> 16), (uint8_t)(c >> 8), (uint8_t)c);
  shown = c;
}

// ------------------------------------------------------------------
void i2c1Begin() {
  Wire1.begin(SDA1_PIN, SCL1_PIN, 400000);
}

void houseBegin() {
  pinMode(CHG_PIN, INPUT_PULLUP);
  pinMode(PGOOD_PIN, INPUT_PULLUP);
  pinMode(GREEN_PIN, OUTPUT);
  pinMode(RED_PIN, OUTPUT);
  i2c1Begin();
}

void houseTick(uint32_t now) {
  static uint32_t slow = 0, fast = 0;
  if (now - fast >= 100) { fast = now; ledTick(); }
  if (now - slow >= 1000) {
    slow = now;
    batteryTick();
    oledTick();
    bool save;
    { GloveGuard g; save = glove.paramsToSave(millis()); }
    if (save) settingsSave();
  }
}
