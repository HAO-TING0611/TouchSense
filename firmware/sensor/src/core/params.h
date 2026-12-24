// 可調整的參數（PROTOCOL.md 第 9 節）
#pragma once
#include "protocol.h"

namespace ts {

enum ParamId : uint8_t {
  P_HOT_WARN = 1, P_HOT_STRONG, P_COLD, P_TEMP_HYST, P_DIST_ALERT, P_DIST_HYST, P_CONF_MIN, P_MOTOR_MASK, P_MOTOR_MAX,
  P_BUZZER, PARAM_SAVED = P_BUZZER, P_TEST_MODE = 0x40, PARAM_ALL = 0xFF,
};

constexpr int32_t STRENGTH_MIN = 64, STRENGTH_MAX = 255;   // 震動強度（P_MOTOR_MAX）最弱與最強的設定值

class Params {
 public:
  Params();
  int32_t operator[](uint8_t id) const { return v_[id]; }
  static bool known(uint8_t id) { return id >= 1 && id <= PARAM_SAVED; }
  ParamResult set(uint8_t id, int32_t value);   // 只處理會保存的參數；P_TEST_MODE 由 Glove 處理
  bool dirty = false;

 private:
  int32_t v_[PARAM_SAVED + 1];
};

}  // namespace ts
