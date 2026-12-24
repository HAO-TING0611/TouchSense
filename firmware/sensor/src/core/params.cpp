#include "params.h"
#include <algorithm>
#include "haptic.h"

namespace ts {

static const struct { int32_t lo, hi, def; } TABLE[PARAM_SAVED + 1] = {
  {0, 0, 0},
  {2500, 15000, 5000},   // 高溫預警，°C × 100
  {2500, 15000, 6000},   // 高溫強預警
  {-2000, 2000, 500},    // 低溫提示
  {0, 1000, 300},        // 溫度遲滯
  {50, 1000, 150},       // 警戒距離，mm
  {0, 200, 20},          // 距離遲滯
  {0, 255, 128},         // 視覺信心值門檻，1/255
  {0, M_ALL, M_ALL},     // 馬達開關
  {STRENGTH_MIN, STRENGTH_MAX, STRENGTH_MAX},   // 震動強度，見 Glove::settingDuty
  {0, 1, 1},             // 蜂鳴器
};

Params::Params() {
  for (int i = 0; i <= PARAM_SAVED; i++) v_[i] = TABLE[i].def;
}

ParamResult Params::set(uint8_t id, int32_t value) {
  if (!known(id)) return RES_UNKNOWN_ID;
  const auto& t = TABLE[id];
  const int32_t v = id == P_MOTOR_MASK ? value & t.hi : std::max(t.lo, std::min(value, t.hi));   // 不存在的馬達直接清掉
  const bool allOff = id == P_MOTOR_MASK && v == 0;
  const bool wrongOrder = (id == P_HOT_WARN && v >= v_[P_HOT_STRONG]) || (id == P_HOT_STRONG && v <= v_[P_HOT_WARN]);
  if (allOff || wrongOrder) return RES_REJECTED;
  if (v_[id] != v) dirty = true;
  v_[id] = v;
  return v == value ? RES_OK : RES_CLAMPED;
}

}  // namespace ts
