#include "bench.h"
#include "haptic.h"

namespace ts {

constexpr uint32_t SEQ_PERIOD = 1000, SEQ_ON = 500, RAMP_PERIOD = 600;
constexpr int RAMP_FROM = 40, RAMP_STEP = 10;
static const uint8_t SEQ[] = {2, 4, 5, 6};      // 依序震的馬達編號

bool Bench::start(uint32_t now, const TestRequest& r, uint8_t setting) {
  const bool fitted = r.arg >= 1 && r.arg <= 6 && (M_ALL >> (r.arg - 1) & 1);   // 1、3 號沒有馬達：照做的話，使用者會以為是壞了
  if (!fitted && (r.arg || r.item == TI_MOTOR_RAMP)) return false;
  item_ = r.item;
  motor_ = r.arg;
  duty_ = r.item == TI_MOTOR_RAMP ? RAMP_FROM : r.value ? r.value : setting;
  ms_ = r.ms == 0 ? 500 : r.ms < 50 ? 50 : r.ms > 5000 ? 5000 : r.ms;   // 上限 5 秒，馬達不會一直開著
  t0_ = now;
  step_ = -1;
  finished_ = false;
  return true;
}

bool Bench::tick(uint32_t now, uint8_t cap) {
  uint32_t t = now - t0_;
  int step = 0;
  if (item_ == TI_MOTOR) {
    finished_ = t >= ms_;
  } else if (item_ == TI_MOTOR_SEQ) {
    step = (int)(t / SEQ_PERIOD);
    finished_ = step >= (int)sizeof(SEQ);
  } else {
    step = (int)(t / RAMP_PERIOD);
    finished_ = RAMP_FROM + RAMP_STEP * step > cap;    // 到保護上限為止，再往上強度也不會變
  }
  if (finished_ || step == step_) return false;
  step_ = step;
  if (item_ == TI_MOTOR_SEQ) motor_ = SEQ[step];
  if (item_ == TI_MOTOR_RAMP) duty_ = (uint8_t)(RAMP_FROM + RAMP_STEP * step);
  return true;
}

uint8_t Bench::motors(uint32_t now) const {
  if (item_ == TI_MOTOR_SEQ && (now - t0_) % SEQ_PERIOD >= SEQ_ON) return 0;
  return motor_ ? (uint8_t)(1 << (motor_ - 1)) : (uint8_t)M_ALL;
}

}  // namespace ts
