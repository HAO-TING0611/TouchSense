// I2C0 上的兩顆感測器，各用一個任務。
// 熱像函式庫讀一幀會等 125 ms，和 ToF 放在同一個任務會讓 ToF 資料超過 200 ms 的期限；
// 匯流排底層每次傳輸都有上鎖，可以輪流使用；但 TwoWire 物件的接收緩衝區沒有保護，
// 所以兩個任務「一定要」各用自己的物件（熱像用 thermalWire、ToF 用 tofWire），不然會讀到對方的資料。
#include <Adafruit_MLX90640.h>
#include <SparkFun_VL53L5CX_Library.h>
#include <Wire.h>
#include <atomic>
#include "board.h"

using namespace ts;

SensorStats tofStats, thermalStats;
volatile uint8_t tofValid = 0;
volatile uint16_t thermalBad = 0;
volatile float thermalAvg = 0;
volatile bool streamTof = false, streamThermal = false;
LineState lineSda = LINE_PULLED_UP, lineScl = LINE_PULLED_UP;

// 和 Wire 共用同一條匯流排（I2C0），但有自己的緩衝區。要在 Wire.begin() 之後呼叫 attach()
class SecondWire : public TwoWire {
 public:
  SecondWire() : TwoWire(0) {}
  bool attach() {
    rxBuffer = (uint8_t*)malloc(bufferSize);
    txBuffer = (uint8_t*)malloc(bufferSize);
    return rxBuffer && txBuffer && begin();      // 匯流排已經啟動，begin() 只會建立這個物件的鎖
  }
  // ToF 函式庫讀取失敗時會回報「成功」，並把上一次的內容當成新資料（實測斷線後 29 mm 變成假的 7 mm），
  // 所以在這裡自己記下有沒有讀不完整
  bool failed = false;
  using TwoWire::requestFrom;
  size_t requestFrom(uint8_t addr, size_t len, bool stop) override {
    size_t got = TwoWire::requestFrom(addr, len, stop);
    if (got != len) failed = true;
    return got;
  }
};
// 熱像函式庫等下一個子頁時會不停讀狀態暫存器（2 byte，bit 3 = 有新資料），白白佔住匯流排。
// 還沒好就先睡 2 ms 再讓它問。其他 2 byte 的讀取偶爾也會多睡一次，每個子頁最多約 6 ms，趕得上 62.5 ms 的週期
class ThermalWire : public SecondWire {
 public:
  using SecondWire::requestFrom;
  size_t requestFrom(uint8_t addr, size_t len, bool stop) override {
    size_t got = SecondWire::requestFrom(addr, len, stop);
    if (len == 2 && got == 2 && !(rxBuffer[1] & 0x08)) vTaskDelay(pdMS_TO_TICKS(2));
    return got;
  }
};
// ToF 函式庫啟動時會一直等到指定的回應，感測器中途斷線就永遠等不完（vl53l5cx_api.cpp 的 _vl53l5cx_poll_for_answer）。
// 啟動期間只要有一次讀不到、或拖太久，這次就算失敗：之後輪流給它每一種等得到的值，讓它儘快跑完
class TofWire : public SecondWire {
 public:
  uint32_t startAt = 0;                          // 開始啟動的時間，0 = 不在啟動
  using SecondWire::requestFrom;
  size_t requestFrom(uint8_t addr, size_t len, bool stop) override {
    size_t got = SecondWire::requestFrom(addr, len, stop);
    if (!startAt || (!failed && millis() - startAt < 30000)) return got;
    static const uint8_t ANSWERS[] = {0, 1, 2, 3, 0x10};
    static uint8_t turn = 0;
    turn = (uint8_t)((turn + 1) % sizeof(ANSWERS));
    memset(rxBuffer, ANSWERS[turn], len);
    rxIndex = 0;
    rxLength = len;
    failed = true;
    return len;
  }
};
static ThermalWire thermalWire;
static TofWire tofWire;
static SecondWire scanWire;                      // 給測試掃描用，理由相同

// 讀 1 byte 判斷裝置在不在。不用「空寫入」：在這個核心版本會間隔回報假的回應
bool ping(TwoWire& w, uint8_t addr) {
  bool ok = w.requestFrom(addr, (uint8_t)1) == 1;
  while (ok && w.available()) w.read();
  return ok;
}

// 重開機後第一次讀取偶爾沒有回應（實測 3 次重置有 1 次，2 ms 後就正常），所以連續沒回應才算不在
static bool present(TwoWire& w, uint8_t addr) {
  for (int i = 0; i < 10; i++) {
    if (ping(w, addr)) return true;
    vTaskDelay(pdMS_TO_TICKS(20));
  }
  return false;
}

// 兩顆都收到第一幀、或確定失敗，才離開 INIT。只看「初始化完成」不夠：ToF 載入韌體時佔住匯流排，會被誤判成異常
static void tried(uint8_t bit) {
  static uint8_t done = 0;
  GloveGuard g;
  if (done == 3) return;
  done |= bit;
  if (done == 3) glove.sensorsReady(millis());
}

// ------------------------------------------------------------------ 線路監看時暫停
static std::atomic<bool> parkAsked{false};
static std::atomic<uint8_t> parked{0};
static bool running = false;                     // 感測器任務有沒有啟動

// 任務走到這裡時不在傳輸中，可以安全地停住。停過回傳 true
static bool parkPoint(uint8_t bit) {
  if (!parkAsked) return false;
  parked |= bit;
  while (parkAsked) vTaskDelay(pdMS_TO_TICKS(5));
  parked &= (uint8_t)~bit;
  return true;
}

static void nap(uint32_t ms, uint8_t bit) {      // 可以隨時被暫停的等待
  for (uint32_t t0 = millis(); millis() - t0 < ms && !parkPoint(bit);) vTaskDelay(pdMS_TO_TICKS(20));
}

static void track(SensorStats& s, uint32_t& last) {
  uint32_t now = millis();
  if (s.frames && last && now - last > s.worstMs) s.worstMs = now - last;   // last = 0：剛初始化或剛暫停過，不算間隔
  last = now;
  s.frames = s.frames + 1;
}

// ------------------------------------------------------------------ VL53L5CX
static SparkFun_VL53L5CX tof;
static VL53L5CX_ResultsData tofRaw;

// 不用函式庫的 begin()：它每次都配置新的記憶體而且不釋放，也等到載入完韌體才能改用大封包
static bool startTof() {
  static SparkFun_VL53L5CX_IO io;
  static VL53L5CX_Configuration dev;
  if (!present(tofWire, 0x29)) return false;
  tofStats.inits = tofStats.inits + 1;
  memset(&dev, 0, sizeof(dev));                  // 每次都從頭開始，和第一次一樣
  io.setMaxPacketSize(128);                      // Wire 的緩衝區大小
  dev.platform.VL53L5CX_i2c = tof.VL53L5CX_i2c = &io;
  tof.Dev = &dev;
  tofWire.failed = false;
  tofWire.startAt = millis() | 1;
  bool ok = io.begin(0x29, tofWire) && vl53l5cx_init(&dev) == 0 &&     // 載入 84 KB 韌體，約 2–10 秒
            tof.setResolution(64) && tof.setRangingFrequency(15) &&
            tof.setTargetOrder(SF_VL53L5CX_TARGET_ORDER::CLOSEST) && tof.startRanging();   // 同一區有兩個目標時取近的
  tofWire.startAt = 0;
  return ok && !tofWire.failed;
}

static uint16_t tofMm(int i) {
  uint8_t st = tofRaw.target_status[i];
  if (tofRaw.nb_target_detected[i] == 0 || (st != 5 && st != 6 && st != 9)) return 0;
  int16_t mm = tofRaw.distance_mm[i];
  return mm > 0 ? (uint16_t)mm : 0;
}

static void printTof() {                         // @D 幀數 錯誤數 64 個距離（感測器原始順序）
  static char b[64 * 6 + 40];
  int n = snprintf(b, 40, "@D %lu %lu ", (unsigned long)tofStats.frames, (unsigned long)tofStats.errors);
  for (int i = 0; i < 64; i++) n += snprintf(b + n, sizeof(b) - n, i ? ",%u" : "%u", tofMm(i));
  outLine(b);
}

static void tofTask(void*) {
  uint32_t last = 0;
  for (;;) {
    vTaskPrioritySet(nullptr, 1);                // 載入韌體時排在熱像後面，不然會佔住匯流排約 1 秒，熱像警示會中斷
    bool ok = startTof();
    vTaskPrioritySet(nullptr, 3);
    if (!ok) { tried(1); nap(3000, 1); continue; }
    uint32_t alive = millis();
    while (millis() - alive < 2000) {            // 2 秒沒有資料就重新初始化
      if (parkPoint(1)) { alive = millis(); last = 0; }
      tofWire.failed = false;
      bool ready = tof.isDataReady();
      if (tofWire.failed) {
        tofStats.errors = tofStats.errors + 1;
      } else if (ready) {
        if (tof.getRangingData(&tofRaw) && !tofWire.failed) {
          uint16_t mm[64];
          uint8_t valid = 0;
          for (int i = 0; i < 64; i++) {
            int r = i / 8, c = i % 8;
            int x = TOF_SWAP_XY ? r : c, y = TOF_SWAP_XY ? c : r;
            if (TOF_FLIP_X) x = 7 - x;
            if (TOF_FLIP_Y) y = 7 - y;
            mm[y * 8 + x] = tofMm(i);
            valid += mm[y * 8 + x] != 0;
          }
          tofValid = valid;
          if (TOF_GLARE_FIX) dropWindowGlare(mm);
          track(tofStats, last);
          alive = millis();
          { GloveGuard g; glove.onTof(millis(), mm); }
          tried(1);
          if (streamTof && tofStats.frames % 2 == 0) printTof();
        } else {
          tofStats.errors = tofStats.errors + 1;
        }
      }
      vTaskDelay(pdMS_TO_TICKS(5));
    }
    tried(1);                                    // 初始化成功但一直沒有資料，也算試過
    last = 0;
  }
}

// ------------------------------------------------------------------ MLX90640
static Adafruit_MLX90640 mlx;
static float frame[768];

static bool startThermal() {
  if (!present(thermalWire, 0x33)) return false;
  thermalStats.inits = thermalStats.inits + 1;
  // begin() 會讀校正資料，要放慢。核心換時脈時有鎖住匯流排，ToF 這段時間照常讀，只是慢一點
  thermalWire.setClock(EEPROM_HZ);
  const bool ok = mlx.begin(MLX90640_I2CADDR_DEFAULT, &thermalWire);
  thermalWire.setClock(I2C0_HZ);
  if (!ok) return false;
  mlx.setMode(MLX90640_CHESS);
  mlx.setResolution(MLX90640_ADC_18BIT);
  mlx.setRefreshRate(MLX90640_16_HZ);            // 16 Hz 子頁 = 8 Hz 完整畫面
  for (int i = 0; i < 4; i++) mlx.getFrame(frame);   // 上電後前幾幀不完整，丟掉
  return true;
}

static void printThermal() {                     // @T 幀數 錯誤數 資料：每像素 2 字元，(°C + 40) × 10，4095 = 無效
  static const char B64[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  static char b[768 * 2 + 40];
  int n = snprintf(b, 40, "@T %lu %lu ", (unsigned long)thermalStats.frames, (unsigned long)thermalStats.errors);
  for (float t : frame) {
    int v = isnan(t) || t < -40 || t > 300 ? 4095 : (int)lroundf((t + 40) * 10);
    b[n++] = B64[v >> 6];
    b[n++] = B64[v & 63];
  }
  b[n] = 0;
  outLine(b);
}

static bool thermalWanted() { GloveGuard g; return glove.thermalWanted(); }

static void thermalTask(void*) {
  static int16_t c100[768];
  uint32_t last = 0;
  for (;;) {
    if (!thermalWanted()) { tried(2); nap(500, 2); continue; }   // 低電量時刻意關閉：也算試過，不能擋住開機
    bool ok = startThermal();
    if (!ok) { tried(2); nap(3000, 2); continue; }
    last = 0;
    for (int bad = 0; bad < 5 && thermalWanted();) {   // 連續 5 次失敗、太慢（晶片重開機會退回 2 Hz）或整張無效就重新設定
      if (parkPoint(2)) break;                   // 監看時感測頭可能斷過電，晶片會退回 2 Hz，所以重新設定
      uint32_t t0 = millis();
      if (mlx.getFrame(frame) != 0) {
        thermalStats.errors = thermalStats.errors + 1;
        if (++bad == 5) tried(2);
        vTaskDelay(pdMS_TO_TICKS(10));
        continue;
      }
      const uint32_t took = millis() - t0;
      uint16_t broken = 0;
      float sum = 0;
      if (THERMAL_TURNED) for (int i = 0; i < 768; i++) c100[i] = TEMP_INVALID;
      for (int i = 0; i < 768; i++) {
        float t = frame[i];
        int x = THERMAL_FLIP_X ? 31 - i % 32 : i % 32, y = THERMAL_FLIP_Y ? 23 - i / 32 : i / 32;
        int at = THERMAL_TURNED ? thermalUpright(i) : y * 32 + x;
        bool good = !isnan(t) && t >= -40 && t <= 300;
        if (at >= 0) c100[at] = good ? (int16_t)lroundf(t * 100) : TEMP_INVALID;
        if (good) sum += t; else broken++;
      }
      bad = took > 400 || broken > 700 ? bad + 1 : 0;   // 幾乎整張無效：開機時讀到的校正資料是壞的
      thermalBad = broken;
      thermalAvg = broken < 768 ? sum / (768 - broken) : 0;
      track(thermalStats, last);
      { GloveGuard g; glove.onThermal(millis(), c100); }
      tried(2);
      if (streamThermal && thermalStats.frames % 2 == 0) printThermal();
      vTaskDelay(1);
    }
  }
}

static void weakLow(uint8_t pin, bool on) {      // 用最弱的驅動（約 5 mA）拉低，或放開
  if (on) {
    digitalWrite(pin, HIGH);
    pinMode(pin, INPUT | OUTPUT_OPEN_DRAIN);
    gpio_set_drive_capability((gpio_num_t)pin, GPIO_DRIVE_CAP_0);
    digitalWrite(pin, LOW);
  } else {
    digitalWrite(pin, HIGH);
    gpio_set_drive_capability((gpio_num_t)pin, GPIO_DRIVE_CAP_DEFAULT);
    pinMode(pin, INPUT);
  }
}

// 拉低 20 µs 還是高 = 碰到 3V3。量 SDA 時先拉低 SCL，匯流排上才不會出現假的 START / STOP
static bool stuckHigh(uint8_t pin) {
  if (pin == SDA0_PIN) { weakLow(SCL0_PIN, true); delayMicroseconds(5); }
  weakLow(pin, true);
  delayMicroseconds(20);
  bool high = digitalRead(pin);
  weakLow(pin, false);
  if (pin == SDA0_PIN) { delayMicroseconds(5); weakLow(SCL0_PIN, false); }
  return high;
}

// 量一條線：內部下拉拉得低 = 沒有外部上拉，這時改用內部上拉再量一次：拉得高 = 線沒接通，拉不高 = 感測頭沒電或短路到地
LineState checkLine(uint8_t pin, uint32_t settleUs) {
  pinMode(pin, INPUT_PULLDOWN);
  delayMicroseconds(settleUs);
  if (digitalRead(pin)) return stuckHigh(pin) ? LINE_STUCK_HIGH : LINE_PULLED_UP;
  pinMode(pin, INPUT_PULLUP);
  delayMicroseconds(settleUs);
  bool open = digitalRead(pin);
  pinMode(pin, INPUT);
  return open ? LINE_OPEN : LINE_LOW;
}
const char* const LINE_TEXT[] = {"低（沒電、短路到地或晶片卡住）", "正常", "碰到 3V3", "線沒接通"};

// 重開機如果剛好打斷傳輸，感測器會一直把 SDA 拉低，之後誰都不能說話。啟動前先送時脈讓它放開。
static void freeBus() {
  pinMode(SDA0_PIN, INPUT_PULLUP);
  pinMode(SCL0_PIN, OUTPUT_OPEN_DRAIN | PULLUP);
  digitalWrite(SCL0_PIN, HIGH);
  delayMicroseconds(10);
  for (int i = 0; i < 18 && !digitalRead(SDA0_PIN); i++) {
    digitalWrite(SCL0_PIN, LOW); delayMicroseconds(5);
    digitalWrite(SCL0_PIN, HIGH); delayMicroseconds(5);
  }
  pinMode(SDA0_PIN, OUTPUT_OPEN_DRAIN | PULLUP);   // 補一個 STOP
  digitalWrite(SDA0_PIN, LOW); delayMicroseconds(5);
  digitalWrite(SDA0_PIN, HIGH); delayMicroseconds(5);
}

int scanHead(uint8_t* found, int max) {
  int n = 0;
  if (!running) return 0;
  uint32_t t0 = millis();
  for (uint8_t a = 8; a < 0x78 && n < max && millis() - t0 < 1500; a++) if (ping(scanWire, a)) found[n++] = a;
  return n;
}

bool sensorsPark(uint32_t timeoutMs) {
  if (!running) return true;
  parkAsked = true;
  for (uint32_t t0 = millis(); parked != 3; vTaskDelay(pdMS_TO_TICKS(5)))
    if (millis() - t0 > timeoutMs) { parkAsked = false; return false; }
  Wire.end();
  return true;
}

// 啟動或恢復。有線碰到 3V3 時不能送訊號：維持停止並回傳 false。修好後再監看一次或重開機就會啟動
bool sensorsResume() {
  lineSda = checkLine(SDA0_PIN);
  lineScl = checkLine(SCL0_PIN);
  if (lineSda == LINE_STUCK_HIGH || lineScl == LINE_STUCK_HIGH) return false;
  freeBus();
  Wire.begin(SDA0_PIN, SCL0_PIN, I2C0_HZ);
  parkAsked = false;
  if (running) return true;
  thermalWire.attach();
  tofWire.attach();
  scanWire.attach();
  running = true;
  xTaskCreatePinnedToCore(tofTask, "tof", 8192, nullptr, 3, nullptr, 0);
  xTaskCreatePinnedToCore(thermalTask, "thermal", 12288, nullptr, 2, nullptr, 0);
  return true;
}

void sensorsBegin() {
  if (!sensorsResume()) tried(3);                // 不會有資料了：直接告知感測器異常
}
