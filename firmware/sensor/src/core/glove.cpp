#include "glove.h"
#include <algorithm>

namespace ts {

// ------------------------------------------------------------------ 送出
void Glove::sendPacket(uint8_t type, const uint8_t* payload, size_t len) {
  uint8_t& seq = type < 0x40 ? seqEnd_ : seqHop_;
  size_t n = encodePacket(tx_, type, seq++, payload, len);
  send_(ctx_, tx_, n);
}

void Glove::event(uint8_t id, uint8_t a, uint8_t b, uint8_t c, int16_t v1, uint16_t v2, uint32_t v3) {
  uint8_t p[16];
  put32(p, now_);
  p[4] = id; p[5] = a; p[6] = b; p[7] = c;
  put16(p + 8, (uint16_t)v1);
  put16(p + 10, v2);
  put32(p + 12, v3);
  sendPacket(T_EVENT, p, sizeof(p));
}

void Glove::sendStatus() {
  const Phrase& cur = arb_.current();
  bool testing = life_ == LC_TEST;
  uint8_t p[28];
  p[0] = PROTO_VERSION; p[1] = life_; p[2] = features_; p[3] = conn_; p[4] = batt_; p[5] = battPct_;
  put16(p + 6, battMv_);
  p[8] = power_;
  p[9] = testing ? test_.pattern : cur.pattern;
  p[10] = testing ? PRIO_NONE : cur.prio;
  p[11] = streams_;
  put32(p + 12, errors_);
  put32(p + 16, now_);
  put16(p + 20, parser_.crcErrors());
  put16(p + 22, seqLost_);
  p[24] = dutyCap();
  p[25] = FW_MAJOR; p[26] = FW_MINOR; p[27] = FW_PATCH;
  sendPacket(T_STATUS, p, sizeof(p));
}

void Glove::sendParam(uint8_t id, ParamResult r) {
  uint8_t p[8] = {id, r, 0, 0};
  int32_t v = id == P_TEST_MODE ? life_ == LC_TEST : Params::known(id) ? params[id] : 0;
  put32(p + 4, (uint32_t)v);
  sendPacket(T_PARAM_VALUE, p, sizeof(p));
}

// ------------------------------------------------------------------ 感測器
void Glove::sensorsReady(uint32_t now) {
  now_ = now;
  if (life_ != LC_INIT) return;                // 超過 INIT_MAX_MS 已經先開始了：晚到的通知不能讓已知的異常重新計時
  readyAt_ = now;
  arb_.notify(N_LINK);                         // 開機就是獨立模式：告知視覺辨識目前不可用
  setLife(LC_RUNNING);                         // 沒有手勢可以「開始任務」，所以開機直接運作
}

void Glove::onTof(uint32_t now, const uint16_t mm[64]) {
  now_ = now;
  if (now - tofAt_ > TOF_MAX_AGE_MS + FAULT_HOLD_MS) {   // 斷到該告知異常那麼久（掉線、線路監看）：之前的距離不能和新的湊成 3 幀
    navFilter_ = NavFilter();
    navFilter_.update(mm);                     // 這一幀算兩次就有中位數：東西還在眼前時，不會先說一聲「解除」
  }
  tofAt_ = now;
  nav_ = navFilter_.update(mm);
  near_ = below(near_, nav_.mm, params[P_DIST_ALERT], params[P_DIST_HYST]);
  anyNear_ = below(anyNear_, nav_.anyMm, params[P_DIST_ALERT], params[P_DIST_HYST]);
  if (streams_ & STREAM_TOF) sendPacket(T_TOF_FRAME, (const uint8_t*)mm, 128);   // ESP32 也是小端序，陣列就是協定要的格式
}

void Glove::onThermal(uint32_t now, const int16_t c100[768]) {
  now_ = now;
  temp_ = readTemp(c100, temp_.hotSide, tofOk() ? nav_.mm : DIST_NONE);
  if (temp_.hot != TEMP_INVALID) thermalAt_ = now;   // 整張都無效 = 沒有資料
  thermalHalf_ = !thermalHalf_;                // 感測 8 Hz，協定只送 4 Hz
  if ((streams_ & STREAM_THERMAL) && thermalHalf_) sendPacket(T_THERMAL_FRAME, (const uint8_t*)c100, MAX_PAYLOAD);
}

// ------------------------------------------------------------------ 電量
uint8_t Glove::dutyFor(uint32_t mv) const {
  // 接著 USB 或不知道電壓時，VSYS 最高可到 4.4 V
  const uint32_t supply = battMv_ && !(power_ & PWR_USB_PRESENT) ? battMv_ : 4400;
  return (uint8_t)std::min(255u * mv / supply, uint32_t{255});
}

uint8_t Glove::settingDuty() const {
  // 設定值選的是電壓：最弱也要轉得起來，整段都有作用，而且不會隨著電池變弱
  const uint32_t step = (uint32_t)(params[P_MOTOR_MAX] - STRENGTH_MIN);
  return dutyFor(MOTOR_START_MV + (MOTOR_MAX_MV - MOTOR_START_MV) * step / (STRENGTH_MAX - STRENGTH_MIN));
}

void Glove::onBattery(bool ok, uint16_t mv, uint8_t pct, uint8_t powerFlags) {
  setError(ERR_FUEL_GAUGE, !ok);
  const bool wasEmpty = empty();
  power_ = (uint8_t)(powerFlags | PWR_XIAO_POWERED);   // 開機後 XIAO 一直有電，韌體還不會關掉它（第 10.4 節）
  battMv_ = ok ? mv : 0;
  battPct_ = ok ? pct : 255;
  BattStage s = ok ? BATT_NORMAL : batt_;      // 讀不到就維持原本的階段
  if (ok) {
    static const uint8_t limit[4] = {20, 10, 5, 3};
    for (int i = 0; i < 4; i++)
      if (pct < limit[i] + (batt_ > i ? 3 : 0)) s = (BattStage)(i + 1);   // 回升 3 % 才離開該階段
  }
  const bool worse = s > batt_;
  if (s != batt_) event(worse ? EVT_DEGRADED : EVT_RECOVERED, DEG_BATTERY, s, batt_, 0, 0, errors_);
  batt_ = s;
  if (!empty()) {
    arb_.cancel(N_SHUTDOWN);
    if (worse) arb_.notify(N_BATTERY);
  } else if (!wasEmpty) {                      // 剛用完，或階段沒變但拔掉了 USB：每次安靜下來之前都要先說
    arb_.notify(N_SHUTDOWN);
    arb_.cancel(N_BATTERY);                    // 「即將關機」已經包含電量不足，充電後才補播就是說第二次
  }
  if (s == BATT_NORMAL) arb_.cancel(N_BATTERY);
}

// ------------------------------------------------------------------ 功能開關
void Glove::setFeatures(uint32_t now, uint8_t mask, ModeSource src) {
  now_ = now;
  if (mask > FEAT_ALL || mask == features_ || life_ == LC_INIT || life_ == LC_TEST) return;
  uint8_t old = features_;
  features_ = mask;
  arb_.cancel(N_MODE_ON);
  arb_.cancel(N_MODE_OFF);
  arb_.notify(old & ~mask ? N_MODE_OFF : N_MODE_ON);   // 有任何一項被關掉，就用「關閉」的樣式
  modeAt_ = now;
  if (!(mask & FEAT_SHARP)) arb_.stopAlerts(1 << ALERT_SHARP);
  if (!(mask & FEAT_THERMAL)) arb_.stopAlerts(1 << ALERT_HOT_WARN | 1 << ALERT_HOT_STRONG | 1 << ALERT_COLD);
  event(EVT_MODE_CHANGED, mask, old, src);
}

// ------------------------------------------------------------------ 收到封包
void Glove::onUart(uint32_t now, const uint8_t* data, size_t len) {
  now_ = now;
  parser_.feed(now, data, len, onPacketThunk, this);
}

void Glove::onPacket(const Packet& p) {
  if (p.type == T_HB_XIAO) {
    if (p.len < 18) return;
    seqLost_ = (uint16_t)(seqLost_ + seqXiao_.onSeq(now_, p.seq));
    xiaoSeen_ = true;
    xiaoAt_ = now_;
    xiaoProto_ = p.payload[0];
    xiao_.flags = p.payload[1];
    xiao_.fps = p.payload[2];
    xiao_.rssi = (int8_t)p.payload[3];
    xiao_.crcErrors = get16(p.payload + 8);
    memcpy(xiao_.fw, p.payload + 15, 3);
    return;
  }
  if (p.type >= 0x40) return;
  if (xiaoProto_ != PROTO_VERSION) return;     // 版本不符：不解讀任何端對端訊息
  seqLost_ = (uint16_t)(seqLost_ + seqPhone_.onSeq(now_, p.seq));
  if (p.type == T_TEST_RUN) {                  // 開機中也收：要停止測試、或說明為什麼不能測
    if (p.len < 6) return;
    runTest(now_, TestRequest{p.payload[0], p.payload[1], p.payload[2], get16(p.payload + 4), true});
    return;
  }
  if (life_ == LC_INIT) return;
  switch (p.type) {
    case T_VISION_RESULT: onVision(p); break;
    case T_PARAM_SET: onParamSet(p); break;
    case T_PARAM_GET:
      if (p.len < 1) return;
      if (p.payload[0] == PARAM_ALL) {
        for (uint8_t i = 1; i <= PARAM_SAVED; i++) sendParam(i, RES_OK);
        sendParam(P_TEST_MODE, RES_OK);
      } else {
        uint8_t id = p.payload[0];
        sendParam(id, Params::known(id) || id == P_TEST_MODE ? RES_OK : RES_UNKNOWN_ID);
      }
      break;
    case T_MODE_SET:
      if (p.len >= 1) setFeatures(now_, p.payload[0], SRC_PHONE);
      break;
    case T_HAPTIC_TEST: onHapticTest(p); break;
    case T_STREAM_CTRL:
      if (p.len >= 1) streams_ = p.payload[0] & (STREAM_TOF | STREAM_THERMAL);   // 沒有 IMU，也不送 LOG
      break;
  }
}

void Glove::onVision(const Packet& p) {
  if (p.len < 9 || p.payload[8] > 3 || p.len < 9 + 6 * p.payload[8]) return;
  if (!visionSeen_ || now_ - visionAt_ > VISION_MAX_AGE_MS) {   // 中斷過：之前的結果不能和新的湊成 3 筆
    visionSince_ = now_;
    hazard_.clear();
  }
  visionSeen_ = true;
  visionAt_ = now_;
  frameId_ = get16(p.payload);
  uint8_t cls = HAZ_NONE;
  for (int i = 0; i < p.payload[8] && !cls; i++) {               // 依信心值由高到低排列，取第一筆合格的
    const uint8_t* d = p.payload + 9 + 6 * i;
    if (d[0] >= HAZ_BLADE && d[0] <= HAZ_SCISSORS && d[1] >= params[P_CONF_MIN]) cls = d[0];
  }
  hazard_.add((HazardClass)cls);
}

void Glove::onParamSet(const Packet& p) {
  if (p.len < 8) return;
  uint8_t id = p.payload[0];
  int32_t v = (int32_t)get32(p.payload + 4);
  ParamResult r;
  if (id == P_TEST_MODE) {
    bool on = v != 0;
    // 線路監看也顯示成 LC_TEST，但那不是震動預實驗，不能從這裡進出
    bool allowed = !service_ && (!on || life_ == LC_TEST || (conn_ == CONN_CONNECTED && (life_ == LC_RUNNING || life_ == LC_READY)));
    if (allowed) setTestMode(on);
    r = !allowed ? RES_REJECTED : v == 0 || v == 1 ? RES_OK : RES_CLAMPED;
  } else {
    r = setParam(now_, id, v);
  }
  sendParam(id, r);
}

bool Glove::paramsToSave(uint32_t now) {
  if (!params.dirty || now - dirtyAt_ < 1000) return false;
  params.dirty = false;
  return true;
}

// ------------------------------------------------------------------ 連線
void Glove::updateLink() {
  bool xiaoAlive = this->xiaoAlive();
  // 還不會用 GPIO 40 斷電重啟 XIAO（第 10.2 節 T3）：只標示連線異常
  setError(ERR_XIAO_LINK, !xiaoAlive && now_ > XIAO_MAX_AGE_MS);
  setError(ERR_PROTO_MISMATCH, xiaoAlive && xiaoProto_ != PROTO_VERSION);
  setError(ERR_CAMERA, xiaoAlive && !(xiao_.flags & XF_CAM_OK));

  Conn c = xiaoAlive && (xiao_.flags & XF_PHONE_CTRL) && xiaoProto_ == PROTO_VERSION && batt_ == BATT_NORMAL
               ? CONN_CONNECTED : CONN_STANDALONE;
  bool fresh = visionSeen_ && now_ - visionAt_ <= VISION_MAX_AGE_MS;
  bool visionWas = visionOk_;
  bool lost = (visionWas || (alerts_ & (1 << ALERT_SHARP))) && (c == CONN_STANDALONE || !fresh);
  if (c == CONN_STANDALONE || !fresh) visionOk_ = false;
  else if (now_ - visionSince_ >= 1000) visionOk_ = true;     // 連續收到 1 s 才算恢復，避免斷斷續續時一直告知
  if (visionOk_ || (c == CONN_CONNECTED && !(features_ & FEAT_SHARP))) arb_.cancel(N_LINK);   // 已經恢復，不要晚到才說不可用
  if (!fresh) hazard_.clear();
  setError(ERR_VISION_STALE, c == CONN_CONNECTED && !fresh);

  if (c != conn_) {
    event(c == CONN_CONNECTED ? EVT_RECOVERED : EVT_DEGRADED, DEG_LINK, c, conn_, 0, 0, errors_);
    conn_ = c;
    if (c == CONN_STANDALONE) {
      streams_ = 0;
      // 視覺先過期、連線才判定中斷，是同一件事：剛告知過就不重複
      if (lost || !visionLostAt_ || now_ - visionLostAt_ > 2000) arb_.notify(N_LINK);
    }
  } else if (lost) {
    event(EVT_DEGRADED, DEG_VISION_STALE, 0, 0, 0, 0, errors_);
    if (features_ & FEAT_SHARP) {              // 使用者自己關掉尖銳物時，手機本來就不再送結果
      visionLostAt_ = now_;
      arb_.notify(N_LINK);
    }
  } else if (visionOk_ && !visionWas) {
    event(EVT_RECOVERED, DEG_VISION_STALE, 0, 0, 0, 0, errors_);
  }
}

// ------------------------------------------------------------------ 生命週期
void Glove::setLife(Lifecycle l) {
  if (l == life_) return;
  event(EVT_LIFECYCLE_CHANGED, l, life_);
  life_ = l;
}

void Glove::setTestMode(bool on) {
  if (on == (life_ == LC_TEST)) return;
  test_.pattern = PAT_NONE;
  setLife(on ? LC_TEST : LC_RUNNING);
}

// 距離 at 過了多久。超過一小時就停在一小時：毫秒計時約 49.7 天歸零一次，很舊的時間不能又變成「剛剛」
uint32_t Glove::age(uint32_t& at) const {
  constexpr uint32_t HOUR = 3600000;
  if (now_ - at > HOUR) at = now_ - HOUR;
  return now_ - at;
}

void Glove::updateLife() {
  if (life_ == LC_INIT) return;
  if (service_) {                              // 線路監看：感測器是刻意停讀的，不算異常也不告知
    owed_ = false;
    arb_.cancel(N_CLEARED);                    // 監看之前還沒說完的「解除」，結束後才說就不是真的了
    faultShown_ = 0;
    faultSince_[0] = faultSince_[1] = now_;
    setLife(LC_TEST);
    return;
  }
  if (!thermalWanted()) { temp_ = Temp(); thermalOffAt_ = now_; }   // 舊的溫度不能留著用
  uint32_t was = errors_ & (ERR_TOF | ERR_THERMAL);
  // 開機後給每顆感測器一次完整的時間，再開始檢查資料年齡（就緒之前的資料不算舊）
  uint32_t ready = age(readyAt_);
  setError(ERR_TOF, std::min(age(tofAt_), ready) > TOF_MAX_AGE_MS);
  setError(ERR_THERMAL, age(thermalOffAt_) > THERMAL_START_MS && std::min(age(thermalAt_), ready) > THERMAL_MAX_AGE_MS);
  uint32_t is = errors_ & (ERR_TOF | ERR_THERMAL);
  if (is & ~was) {
    event(EVT_DEGRADED, DEG_SENSOR, 0, 0, 0, 0, errors_);
    if (arb_.pending(N_CLEARED)) { arb_.cancel(N_CLEARED); owed_ = true; }   // 還沒說完的「解除」已經不是真的，等恢復再說
  }
  if (was & ~is) event(EVT_RECOVERED, DEG_SENSOR, 0, 0, 0, 0, errors_);
  if (!is) {
    // 異常排除也要主動告知，不能只是安靜下來。低電量刻意關掉熱像不等於修好了
    if (owed_ && (thermalWanted() || !(was & ERR_THERMAL))) arb_.notify(N_CLEARED);
    owed_ = lost_ = false;
  }
  for (int i = 0; i < 2; i++) {                // 掉一兩幀不吵人：每顆各自持續 300 ms 才開始告知
    const uint8_t bit = i ? ERR_THERMAL : ERR_TOF;
    if (!(is & bit)) {
      faultSince_[i] = now_;
      faultShown_ &= (uint8_t)~bit;
    } else if (now_ - faultSince_[i] >= FAULT_HOLD_MS) {
      faultShown_ |= bit;
      owed_ = true;                            // 說過異常，全部恢復時就要說解除，不管哪一顆先好
    }
  }

  if (life_ == LC_TEST) {                      // 測試狀態沒有任何危險警示，條件一變就自動離開（第 9.4 節）
    if (conn_ == CONN_CONNECTED && batt_ == BATT_NORMAL && !is) return;
    setTestMode(false);
  }
  setLife(is || batt_ >= BATT_STAGE3 ? LC_ERROR : batt_ != BATT_NORMAL ? LC_LOW_BATTERY : LC_RUNNING);
}

// ------------------------------------------------------------------ 危險警示
// measured：這次的解除是量到安全的值，而不是資料中斷或功能被關掉
void Glove::setAlert(AlertKind k, bool on, bool measured, int16_t temp) {
  uint8_t bit = (uint8_t)(1 << k);
  if (on == !!(alerts_ & bit)) return;
  uint8_t cls = k == ALERT_SHARP ? hazard_.cls : HAZ_NONE;
  const uint16_t mm = eventMm(k == ALERT_SHARP ? nav_.anyMm : nav_.mm);
  if (on) {
    if (!alerts_) lost_ = false;               // 新的一波警示
    alerts_ |= bit;
    alertAt_[k] = now_;
    arb_.cancel(N_CLEARED);
    event(EVT_ALERT_ON, k, cls, PAT_DANGER, temp, mm, k == ALERT_SHARP ? frameId_ : 0);
  } else {
    alerts_ &= (uint8_t)~bit;
    if (!measured && (errors_ & (ERR_TOF | ERR_THERMAL))) owed_ = lost_ = true;
    bool tell = !alerts_ && measured && !lost_;   // 全部解除、而且是真的安全，才播「解除」
    if (tell) arb_.notify(N_CLEARED);
    else if (!alerts_) arb_.cancel(N_CLEARED);    // 警示期間排隊的是「感測器恢復了」，現在播會被當成危險解除
    event(EVT_ALERT_OFF, k, cls, tell ? PAT_ALERT_CLEARED : PAT_NONE, temp, mm, now_ - alertAt_[k]);
  }
}

void Glove::updateAlerts() {
  bool running = life_ != LC_INIT && life_ != LC_TEST;

  bool visionFresh = conn_ == CONN_CONNECTED && !(errors_ & ERR_VISION_STALE);
  bool sharpOn = running && (features_ & FEAT_SHARP) && visionFresh && tofOk();
  // 相機和 ToF 的方向還沒對齊，先用整個視野的最近距離，寧可多警示。連桌面也算：平放在桌上的刀會和桌面一起被 dropTable 拿掉
  setAlert(ALERT_SHARP, sharpOn && hazard_.active && anyNear_, sharpOn, 0);

  bool tempOn = running && (features_ & FEAT_THERMAL) && thermalOk() && temp_.hot != TEMP_INVALID;
  int32_t h = params[P_TEMP_HYST];
  bool strong = tempOn && above(alerts_ & (1 << ALERT_HOT_STRONG), temp_.hot, params[P_HOT_STRONG], h);
  bool warn = tempOn && !strong && above(alerts_ & (1 << ALERT_HOT_WARN | 1 << ALERT_HOT_STRONG), temp_.hot, params[P_HOT_WARN], h);
  bool cold = tempOn && below(alerts_ & (1 << ALERT_COLD), temp_.cold, params[P_COLD], h);
  // 先開後關：預警升級成強預警時，不會出現「全部解除」的瞬間
  if (strong) setAlert(ALERT_HOT_STRONG, true, true, temp_.hot);
  if (warn) setAlert(ALERT_HOT_WARN, true, true, temp_.hot);
  if (cold) setAlert(ALERT_COLD, true, true, temp_.cold);
  setAlert(ALERT_HOT_STRONG, strong, tempOn, temp_.hot);
  setAlert(ALERT_HOT_WARN, warn, tempOn, temp_.hot);
  setAlert(ALERT_COLD, cold, tempOn, temp_.cold);

  // 電量階段二起沒有熱像與視覺，改用純距離警示頂著
  bool distOn = running && batt_ >= BATT_STAGE2 && (features_ & (FEAT_SHARP | FEAT_THERMAL)) && tofOk();
  setAlert(ALERT_DISTANCE, distOn && near_, distOn, 0);
}

// ------------------------------------------------------------------ 震動測試（預實驗用，第 8.12 節）
void Glove::onHapticTest(const Packet& p) {
  if (p.len < 12) return;
  uint8_t pattern = p.payload[2], unit = p.payload[3], mask = 0;
  uint16_t dur = get16(p.payload + 4);
  if (dur > 10000) dur = 10000;
  if (unit == 0) unit = 15;
  unit = unit < 5 ? 5 : unit > 100 ? 100 : unit;
  for (int i = 0; i < 6; i++) if (p.payload[6 + i]) mask |= (uint8_t)(1 << i);
  uint8_t r = life_ != LC_TEST || service_ ? 1 : pattern < PAT_TEST_CONST || pattern > PAT_TEST_ACCEL ? 2 : 0;
  if (r == 0) {
    test_.pattern = dur && mask ? pattern : (uint8_t)PAT_NONE;
    test_.unit = (uint16_t)(unit * 10);
    test_.dur = pattern == PAT_TEST_DOUBLE ? (uint16_t)(3 * test_.unit) : dur;
    test_.t0 = now_;
    test_.mask = mask;
    memcpy(test_.duty, p.payload + 6, 6);
  }
  bool started = r == 0 && test_.pattern != PAT_NONE;
  event(EVT_HAPTIC_TEST, r, started ? mask : 0, dutyCap(), 0, started ? test_.dur : 0, get16(p.payload));
}

uint8_t Glove::testMotors() {
  if (test_.pattern == PAT_NONE) return 0;
  uint32_t t = now_ - test_.t0, u = test_.unit;
  if (t >= test_.dur) { test_.pattern = PAT_NONE; return 0; }
  switch (test_.pattern) {
    case PAT_TEST_CONST: return test_.mask;
    case PAT_TEST_ACCEL: {                     // 間隔由 4U 線性縮短到 U
      uint32_t at = 0;
      while (at + u <= t) {
        uint32_t gap = 4 * u - 3 * u * at / test_.dur;
        if (t < at + u + gap) return 0;
        at += u + gap;
      }
      return test_.mask;
    }
    default: return t / u % 2 == 0 ? test_.mask : 0;
  }
}

// ------------------------------------------------------------------ 硬體測試（第 8.17 節）
void Glove::runTest(uint32_t now, const TestRequest& r) {
  now_ = now;
  if (r.fromPhone && r.item != TI_STOP && conn_ != CONN_CONNECTED) {   // 連線穩定 1 秒後才算數，否則一開始就會被當成斷線而停掉
    testResult(now, r.item, TV_REJECTED, 0, "手機剛連上，請過一秒再按");
    return;
  }
  switch (r.item) {
    case TI_STOP:
      if (bench_.active()) endBench(TV_STOPPED, "已停止");
      beepMs_ = 0;
      requests_.clear();
      requests_.push(r);                       // 線路監看也要停
      break;
    case TI_MOTOR: case TI_MOTOR_SEQ: case TI_MOTOR_RAMP:
      startBench(r);
      break;
    case TI_BUZZER:
      beep(now, r.ms < 10 ? 200 : r.ms > 2000 ? 2000 : r.ms);
      testResult(now, TI_BUZZER, TV_CHECK, 0, "蜂鳴器應該響一聲");
      break;
    default:
      if (!requests_.push(r)) testResult(now, r.item, TV_REJECTED, 0, "測試太多，請等目前的做完");
  }
}

void Glove::startBench(const TestRequest& r) {
  const char* why = life_ == LC_INIT ? "還在開機，稍後再試"
      : alerts_ ? "正在危險警示，先移開危險物"
      : batt_ >= BATT_STAGE3 ? "電量太低"
      : life_ == LC_TEST && !service_ ? "正在做震動預實驗" : nullptr;
  if (bench_.active()) endBench(TV_STOPPED, "換成新的測試");
  if (!why && !bench_.start(now_, r, settingDuty())) why = "馬達編號不對";
  if (why) testResult(now_, r.item, TV_REJECTED, 0, why);
  else benchFromPhone_ = r.fromPhone;
}

void Glove::endBench(uint8_t verdict, const char* text) {
  uint8_t item = bench_.item();
  bench_.stop();
  testResult(now_, item, verdict, 0, text);
}

bool Glove::takeTest(TestRequest* out) { return requests_.pop(out); }
bool Glove::takeReport(TestReport* out) { return reports_.pop(out); }

void Glove::testResult(uint32_t now, uint8_t item, uint8_t verdict, uint16_t value, const char* text) {
  now_ = now;
  TestReport r;
  r.item = item;
  r.verdict = verdict;
  r.value = value;
  size_t n = strlen(text);
  if (n > TEST_TEXT_MAX) {
    n = TEST_TEXT_MAX;
    while (n && ((uint8_t)text[n] & 0xC0) == 0x80) n--;   // 不要切斷一個中文字
  }
  memcpy(r.text, text, n);
  r.text[n] = 0;
  if (!reports_.push(r)) { reports_.drop(); reports_.push(r); }

  uint8_t p[4 + TEST_TEXT_MAX];
  p[0] = item;
  p[1] = verdict;
  put16(p + 2, value);
  memcpy(p + 4, text, n);
  sendPacket(T_TEST_RESULT, p, 4 + n);
}

bool Glove::setService(uint32_t now, bool on) {
  now_ = now;
  if (on == service_) return true;
  if (on && (life_ == LC_INIT || life_ == LC_TEST)) return false;
  service_ = on;
  test_.pattern = PAT_NONE;
  if (!on) {
    readyAt_ = now;                            // 感測器剛恢復，重新給一段完整的時間才檢查資料年齡
    temp_ = Temp();                            // 監看之前的讀值不能拿來警示
    nav_ = Nav();
    near_ = anyNear_ = false;
    setLife(LC_RUNNING);
  }
  return true;
}

// ------------------------------------------------------------------ 主迴圈
Output Glove::tick(uint32_t now) {
  now_ = now;
  parser_.tick(now, onPacketThunk, this);
  if (life_ == LC_INIT && now > INIT_MAX_MS) sensorsReady(now);   // 有感測器一直啟動不完：不等它，讓另一顆先開始警示
  updateLink();
  updateLife();
  updateAlerts();

  if (now - statusAt_ >= 200) {                // 鄰居心跳在前，STATUS 在後
    statusAt_ = now;
    uint8_t hb[4] = {PROTO_VERSION, batt_, battPct_, 0};
    sendPacket(T_HB_SENSOR, hb, sizeof(hb));
    sendStatus();
  }

  Output out = think();
  if (beepMs_ && now - beepAt_ < beepMs_) out.buzzer = true;
  else beepMs_ = 0;
  return out;
}

Output Glove::think() {
  uint32_t now = now_;
  const uint8_t cap = dutyCap();
  if (bench_.active()) {
    // 測試最久十幾秒，期間壓過一般回饋與異常告知（感測器壞掉時也要能測馬達），但不能壓過危險警示
    if (alerts_) endBench(TV_STOPPED, "出現危險警示，測試中斷");
    else if (batt_ >= BATT_STAGE3) endBench(TV_STOPPED, "電量太低，測試中斷");
    else if (benchFromPhone_ && conn_ != CONN_CONNECTED) endBench(TV_STOPPED, "手機斷線，測試中斷");
    else if (bench_.tick(now, cap)) testResult(now, bench_.item(), TV_RUNNING, bench_.step(cap), "");
    else if (bench_.finished()) endBench(TV_CHECK, "震完了，請確認感覺到的位置和編號一致");
  }

  uint8_t want, duty[6];                       // 要動的馬達與各自的強度；保護上限最後一起套用
  bool buzzer = false;
  const bool benching = bench_.active();
  if (benching || life_ == LC_TEST) {
    ArbiterIn quiet;
    quiet.mute = true;
    quiet.fault = faultShown_;
    arb_.tick(now, quiet);
    want = benching ? bench_.motors(now) : testMotors();
    if (benching) memset(duty, bench_.duty(cap), 6);
    else memcpy(duty, test_.duty, 6);
  } else {
    want = feedback(now);
    const Phrase& cur = arb_.current();
    memset(duty, settingDuty() * cur.strength / 255, 6);
    buzzer = want && cur.buzzer && params[P_BUZZER];
  }
  Output out = {};
  out.buzzer = buzzer;
  uint8_t on = stagger_.step(want);
  for (int i = 0; i < 6; i++)
    if (on & (1 << i)) out.duty[i] = duty[i] < cap ? duty[i] : cap;
  return out;
}

uint8_t Glove::feedback(uint32_t now) {
  ArbiterIn in;
  if (muted()) arb_.cancel(N_CLEARED);         // 靜音期間沒人感覺到警示，恢復後才說「解除」只會讓人搞不清楚
  in.mute = life_ == LC_INIT || muted();
  in.fault = faultShown_;
  in.alerts = alerts_;
  in.battStage = batt_;
  if (features_ & FEAT_GRASP) {
    // 沒有標記 = 「看過了，不是尖銳物」；所以視覺不可用或尖銳物功能關閉時都要標記
    bool unconfirmed = !(visionOk_ && (features_ & FEAT_SHARP));
    if (tofOk()) in.background = phraseNav(nav_, near_, unconfirmed);
    bool marked = in.background.pattern == PAT_UNKNOWN_OBJECT;
    if (marked && !marked_) event(EVT_UNKNOWN_OBJECT, 0, 0, PAT_UNKNOWN_OBJECT, 0, eventMm(nav_.mm));
    marked_ = marked;
  } else if ((features_ & FEAT_THERMAL) && thermalOk()) {
    in.background = phraseTemp(temp_, params[P_HOT_WARN]);
  }

  if (now - modeAt_ > 2000) {                  // 開關確認被警示擋太久就不補播，晚到的確認會讓人搞不清楚在說什麼
    arb_.cancel(N_MODE_ON);
    arb_.cancel(N_MODE_OFF);
  }
  uint8_t want = arb_.tick(now, in), mask = (uint8_t)params[P_MOTOR_MASK];
  if (want & ~mask & M_BACK) want |= M_SIDES;  // 後面那顆關閉：它的提示改由左右一起震
  return want & mask;
}

}  // namespace ts
