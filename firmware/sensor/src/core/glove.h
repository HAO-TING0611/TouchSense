// 手套的全部判斷：感測資料與封包進來，馬達遮罩與封包出去。
// 不含任何 Arduino 函式，所以 test/ 可以在電腦上直接跑。時間一律由呼叫端傳入（ms）。
#pragma once
#include "bench.h"
#include "haptic.h"
#include "packet.h"
#include "params.h"
#include "sense.h"

namespace ts {

constexpr uint8_t FW_MAJOR = 0, FW_MINOR = 2, FW_PATCH = 0;   // 感測端韌體版本
constexpr uint32_t TOF_MAX_AGE_MS = 200, THERMAL_MAX_AGE_MS = 500, THERMAL_START_MS = 3000;
constexpr uint32_t FAULT_HOLD_MS = 300;        // 感測器異常持續這麼久才告知
constexpr uint32_t INIT_MAX_MS = 20000;
constexpr uint32_t VISION_MAX_AGE_MS = 500, XIAO_MAX_AGE_MS = 1000;
constexpr uint32_t MOTOR_MAX_MV = 3000;        // 馬達的額定電壓，任何輸出都不超過
constexpr uint32_t MOTOR_START_MV = 2300;      // 保證轉得起來的電壓：1027 規格書 3-3 的值，還要戴著手套用 ramp 實際量過

struct Output {
  uint8_t duty[6];
  bool buzzer;
};

// XIAO 心跳裡和測試有關的欄位
struct XiaoInfo {
  uint8_t flags = 0, fps = 0, fw[3] = {};
  int8_t rssi = 0;
  uint16_t crcErrors = 0;
};

class Glove {
 public:
  typedef void (*SendFn)(void* ctx, const uint8_t* data, size_t len);
  Glove(SendFn send, void* ctx) : send_(send), ctx_(ctx) {}

  // ---- 輸入
  void sensorsReady(uint32_t now);                                  // 兩顆感測器都初始化過了（不論成敗）
  void onTof(uint32_t now, const uint16_t mm[64]);                  // 畫面座標，0 = 無效
  void onThermal(uint32_t now, const int16_t c100[768]);            // 畫面座標，TEMP_INVALID = 無效
  void onBattery(bool ok, uint16_t mv, uint8_t pct, uint8_t powerFlags);
  void setError(uint32_t flag, bool on) { errors_ = on ? errors_ | flag : errors_ & ~flag; }
  void onUart(uint32_t now, const uint8_t* data, size_t len);
  void setFeatures(uint32_t now, uint8_t mask, ModeSource src);
  ParamResult setParam(uint32_t now, uint8_t id, int32_t value) { dirtyAt_ = now; return params.set(id, value); }

  // ---- 硬體測試（第 8.17、8.18 節）。手機和序列埠都走這裡
  void runTest(uint32_t now, const TestRequest& r);                 // 馬達與蜂鳴器自己做，其餘交給 takeTest() 的呼叫端
  bool takeTest(TestRequest* out);
  void testResult(uint32_t now, uint8_t item, uint8_t verdict, uint16_t value, const char* text);
  bool takeReport(TestReport* out);                                 // 每則結果同時留一份，給序列埠印出來
  bool setService(uint32_t now, bool on);                           // 線路監看：感測器停讀，期間沒有危險警示
  void beep(uint32_t now, uint16_t ms) { beepAt_ = now; beepMs_ = ms; }

  // ---- 每 5 ms 呼叫一次
  Output tick(uint32_t now);

  // ---- 狀態
  Params params;
  uint8_t features() const { return features_; }
  Lifecycle lifecycle() const { return life_; }
  bool connected() const { return conn_ == CONN_CONNECTED; }
  bool visionOk() const { return visionOk_; }
  uint8_t alerts() const { return alerts_; }
  uint32_t errors() const { return errors_; }
  BattStage battStage() const { return batt_; }
  uint8_t battPct() const { return battPct_; }
  uint16_t battMv() const { return battMv_; }
  uint8_t dutyCap() const { return dutyFor(MOTOR_MAX_MV); }
  // 電量用完又沒有接 USB，而且「即將關機」已經播完：不再有任何震動與聲音，燈和螢幕要看得出來
  bool muted() const { return empty() && !arb_.pending(N_SHUTDOWN); }
  uint8_t streams() const { return streams_; }
  const Nav& nav() const { return nav_; }
  const Temp& temp() const { return temp_; }
  const Arbiter& arbiter() const { return arb_; }
  bool xiaoAlive() const { return xiaoSeen_ && now_ - xiaoAt_ <= XIAO_MAX_AGE_MS; }
  const XiaoInfo& xiao() const { return xiao_; }
  uint16_t crcErrors() const { return parser_.crcErrors(); }
  bool thermalWanted() const { return batt_ < BATT_STAGE2; }        // 低電量階段二起關閉熱像
  bool paramsToSave(uint32_t now);                                  // 該寫入 NVS 時回傳 true 一次

 private:
  static void onPacketThunk(void* self, const Packet& p) { static_cast<Glove*>(self)->onPacket(p); }
  void onPacket(const Packet& p);
  void onVision(const Packet& p);
  void onParamSet(const Packet& p);
  void onHapticTest(const Packet& p);
  void sendParam(uint8_t id, ParamResult r);
  void sendStatus();
  void sendPacket(uint8_t type, const uint8_t* payload, size_t len);
  void event(uint8_t id, uint8_t a = 0, uint8_t b = 0, uint8_t c = 0, int16_t v1 = 0, uint16_t v2 = 0, uint32_t v3 = 0);
  void setLife(Lifecycle l);
  void setTestMode(bool on);
  Output think();                                                   // tick() 裡決定馬達輸出的部分：測試或一般回饋
  uint8_t feedback(uint32_t now);                                   // 一般回饋與警示，回傳要動的馬達
  bool empty() const { return batt_ == BATT_SHUTDOWN && !(power_ & PWR_USB_PRESENT); }
  uint8_t dutyFor(uint32_t mv) const;                               // 馬達的平均電壓要到 mv 時的輸出強度
  uint8_t settingDuty() const;                                      // 使用者選的震動強度
  bool tofOk() const { return !(errors_ & ERR_TOF); }
  bool thermalOk() const { return thermalWanted() && !(errors_ & ERR_THERMAL); }
  void startBench(const TestRequest& r);
  void endBench(uint8_t verdict, const char* text);
  void updateLink();
  uint32_t age(uint32_t& at) const;
  void updateLife();
  void updateAlerts();
  void setAlert(AlertKind k, bool on, bool measured, int16_t temp);
  uint8_t testMotors();
  static uint16_t eventMm(uint16_t mm) { return mm == DIST_NONE ? 0 : mm; }

  SendFn send_;
  void* ctx_;
  uint32_t now_ = 0;
  uint8_t tx_[MAX_PAYLOAD + 8];
  uint8_t seqEnd_ = 0, seqHop_ = 0;           // 端對端與鄰居各自的序號

  Arbiter arb_;
  Stagger stagger_;
  NavFilter navFilter_;
  Nav nav_;
  Temp temp_;
  HazardVote hazard_;
  uint32_t tofAt_ = 0, thermalAt_ = 0, readyAt_ = 0, thermalOffAt_ = 0 - THERMAL_START_MS;
  bool near_ = false, anyNear_ = false, marked_ = false;            // 警戒距離內有東西；anyNear_ 連桌面也算，只給尖銳物用
  bool thermalHalf_ = false;

  uint8_t features_ = FEAT_ALL;
  uint8_t alerts_ = 0;
  uint32_t alertAt_[ALERT_KINDS] = {};
  Lifecycle life_ = LC_INIT;
  uint32_t errors_ = 0;
  uint32_t faultSince_[2] = {};                // ToF、熱像
  uint8_t faultShown_ = 0;                     // 已經告知異常的感測器（ERR_TOF、ERR_THERMAL）
  uint32_t modeAt_ = 0;                        // 最近一次改功能開關的時間
  bool owed_ = false;                          // 說過異常、或警示因為感測器壞掉而停止：恢復時還欠使用者一個「解除」
  bool lost_ = false;                          // 這一波警示裡，有一項是因為感測器壞掉而停止的，不知道危險還在不在

  uint8_t rx_[MAX_PAYLOAD_TO_SENSOR + 8];
  PacketParser parser_{rx_, MAX_PAYLOAD_TO_SENSOR};
  SeqCounter seqPhone_, seqXiao_;
  uint16_t seqLost_ = 0;
  bool xiaoSeen_ = false;
  uint32_t xiaoAt_ = 0, statusAt_ = 0;
  uint8_t xiaoProto_ = PROTO_VERSION;
  XiaoInfo xiao_;
  Conn conn_ = CONN_STANDALONE;
  bool visionSeen_ = false, visionOk_ = false;
  uint32_t visionAt_ = 0, visionSince_ = 0, visionLostAt_ = 0;
  uint16_t frameId_ = 0;
  uint8_t streams_ = 0;

  BattStage batt_ = BATT_NORMAL;
  uint8_t battPct_ = 255;
  uint16_t battMv_ = 0;
  uint8_t power_ = PWR_XIAO_POWERED;
  uint32_t dirtyAt_ = 0;

  Bench bench_;
  bool benchFromPhone_ = false, service_ = false;
  uint32_t beepAt_ = 0;
  uint16_t beepMs_ = 0;
  Ring<TestRequest, 8> requests_;
  Ring<TestReport, 12> reports_;

  struct { uint8_t pattern = PAT_NONE, mask = 0, duty[6] = {}; uint16_t unit = 150, dur = 0; uint32_t t0 = 0; } test_;
};

}  // namespace ts
