// 硬體測試：逐顆、依序、遞增強度的馬達測試，以及測試指令與結果的佇列（PROTOCOL.md 第 8.17、8.18 節）
#pragma once
#include "protocol.h"

namespace ts {

constexpr size_t TEST_TEXT_MAX = 180;

struct TestRequest {
  uint8_t item = TI_STOP, arg = 0, value = 0;
  uint16_t ms = 0;
  bool fromPhone = false;
  TestRequest() {}
  TestRequest(uint8_t i, uint8_t a, uint8_t v, uint16_t m, bool phone) : item(i), arg(a), value(v), ms(m), fromPhone(phone) {}
};

struct TestReport {
  uint8_t item = 0, verdict = 0;
  uint16_t value = 0;
  char text[TEST_TEXT_MAX + 1] = {};
};

// 固定大小的先進先出佇列；滿了 push 會回傳 false
template <class T, int N> class Ring {
 public:
  bool push(const T& v) { if (n_ == N) return false; v_[(head_ + n_++) % N] = v; return true; }
  bool pop(T* out) { if (!n_) return false; *out = v_[head_]; drop(); return true; }
  void drop() { if (n_) { head_ = (head_ + 1) % N; n_--; } }
  void clear() { n_ = 0; }
 private:
  T v_[N];
  int head_ = 0, n_ = 0;
};

class Bench {
 public:
  bool start(uint32_t now, const TestRequest& r, uint8_t setting);   // setting：沒有指定強度時用的。參數不合理時回傳 false
  void stop() { item_ = TI_STOP; }
  bool active() const { return item_ != TI_STOP; }
  bool finished() const { return finished_; }
  uint8_t item() const { return item_; }
  bool tick(uint32_t now, uint8_t cap);                // 換到下一步時回傳 true
  uint8_t motors(uint32_t now) const;                  // 現在該動的馬達
  uint8_t duty(uint8_t cap) const { return duty_ < cap ? duty_ : cap; }
  uint16_t step(uint8_t cap) const { return (uint16_t)(motor_ << 8 | duty(cap)); }   // 馬達編號（0 = 全部）與實際強度

 private:
  uint8_t item_ = TI_STOP, motor_ = 0, duty_ = 0;
  uint16_t ms_ = 0;
  uint32_t t0_ = 0;
  int step_ = -1;
  bool finished_ = false;
};

}  // namespace ts
