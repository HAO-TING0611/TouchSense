#include "params.h"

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
  {0, 0x3F, 0x3F},       // 馬達開關
  {64, 255, 255},        // 馬達強度上限
  {0, 1, 1},             // 蜂鳴器
};

Params::Params() {
  for (int i = 0; i <= PARAM_SAVED; i++) v_[i] = TABLE[i].def;
}

ParamResult Params::set(uint8_t id, int32_t value) {
  if (!known(id)) return RES_UNKNOWN_ID;
  ParamResult r = RES_OK;
  if (id == P_MOTOR_MASK) {
    int32_t m = value & 0x3F;                       // 先清掉不存在的馬達，再看是不是全關
    if (m == 0) return RES_REJECTED;
    if (m != value) r = RES_CLAMPED;
    value = m;
  } else {
    int32_t c = value < TABLE[id].lo ? TABLE[id].lo : value > TABLE[id].hi ? TABLE[id].hi : value;
    if (c != value) r = RES_CLAMPED;
    value = c;
  }
  if (id == P_HOT_WARN && value >= v_[P_HOT_STRONG]) return RES_REJECTED;
  if (id == P_HOT_STRONG && value <= v_[P_HOT_WARN]) return RES_REJECTED;
  if (v_[id] != value) dirty = true;
  v_[id] = value;
  return r;
}

}  // namespace ts
