// 手套的全部判斷：感測資料與封包進來，馬達遮罩與封包出去。
// 不含任何 Arduino 函式，所以 test/ 可以在電腦上直接跑。時間一律由呼叫端傳入（ms）。
#pragma once
#include "bench.h"
#include "haptic.h"
#include "packet.h"
#include "params.h"
#include "sense.h"

namespace ts {

constexpr uint32_t TOF_MAX_AGE_MS = 200, THERMAL_MAX_AGE_MS = 500;
constexpr uint32_t VISION_MAX_AGE_MS = 500, XIAO_MAX_AGE_MS = 1000;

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
  void log(uint32_t now, uint8_t level, const char* text);

  // ---- 硬體測試（第 8.17、8.18 節）。手機和序列埠都走這裡
  void runTest(uint32_t now, const TestRequest& r);                 // 馬達與蜂鳴器自己做，其餘交給 takeTest() 的呼叫端
  bool takeTest(TestRequest* out);
  void testResult(uint32_t now, uint8_t item, uint8_t verdict, uint16_t value, const char* text);
  bool takeReport(TestReport* out);                                 // 每則結果同時留一份，給序列埠印出來
  bool setService(uint32_t now, bool on);                           // 線路監看：感測器停讀，期間沒有危險警示
  bool service() const { return service_; }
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
  uint8_t dutyCap() const;
  uint8_t streams() const { return streams_; }
  const Nav& nav() const { return nav_; }
  const Temp& temp() const { return temp_; }
  const Arbiter& arbiter() const { return arb_; }
  bool xiaoAlive() const { return xiaoSeen_ && now_ - xiaoAt_ <= XIAO_MAX_AGE_MS; }
  const XiaoInfo& xiao() const { return xiao_; }
  uint16_t crcErrors() const { return parser_.crcErrors(); }
  uint16_t seqLost() const { return seqLost_; }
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
  Output think();                                                   // tick() 裡決定馬達輸出的部分
  void startBench(const TestRequest& r);
  void endBench(uint8_t verdict, const char* text);
  void updateLink();
  void updateLife();
  void updateAlerts();
  void setAlert(AlertKind k, bool on, bool measured, int16_t temp);
  uint8_t testMotors() const;
  uint16_t navMm() const { return nav_.mm == DIST_NONE ? 0 : nav_.mm; }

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
  uint32_t tofAt_ = 0, thermalAt_ = 0, readyAt_ = 0;
  bool near_ = false, marked_ = false;
  bool thermalHalf_ = false;

  uint8_t features_ = FEAT_ALL;
  uint8_t alerts_ = 0;
  uint32_t alertAt_[ALERT_KINDS] = {};
  Lifecycle life_ = LC_INIT;
  uint32_t errors_ = 0;
  uint32_t faultSince_ = 0;
  bool faultShown_ = false;
  uint32_t modeAt_ = 0;                        // 最近一次改功能開關的時間
  bool owed_ = false;                          // 警示因為資料中斷而停掉，還欠使用者一個交代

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
  bool down_ = false;                          // 「即將關機」已播完
  uint32_t dirtyAt_ = 0;

  Bench bench_;
  bool benchFromPhone_ = false, service_ = false;
  uint32_t beepAt_ = 0;
  uint16_t beepMs_ = 0;
  Ring<TestRequest, 8> requests_;
  Ring<TestReport, 12> reports_;

  struct { uint8_t pattern = PAT_NONE, duty[6] = {}; uint16_t unit = 150, dur = 0; uint32_t t0 = 0; } test_;
};

}  // namespace ts
