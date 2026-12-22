#include "sense.h"

namespace ts {

static uint16_t median3(uint16_t a, uint16_t b, uint16_t c) {
  uint16_t lo = a < b ? a : b, hi = a < b ? b : a;
  return c < lo ? lo : c > hi ? hi : c;
}

// 分左、中、右，並加一點遲滯，目標在交界時不會一直跳
static Side sideOf(float pos, Side was) {        // pos：0 = 最左，1 = 最右
  float l = was == LEFT ? 0.40f : 0.34f, r = was == RIGHT ? 0.60f : 0.66f;
  return pos < l ? LEFT : pos > r ? RIGHT : MIDDLE;
}

Nav NavFilter::update(const uint16_t mm[64]) {
  uint16_t nearest = DIST_NONE;
  for (int i = 0; i < 64; i++)
    if (mm[i] && mm[i] < nearest) nearest = mm[i];
  hist_[at_] = nearest;
  at_ = (uint8_t)((at_ + 1) % 3);
  out_.mm = median3(hist_[0], hist_[1], hist_[2]);
  if (nearest != DIST_NONE) {
    float sum = 0;
    int n = 0;
    for (int i = 0; i < 64; i++)
      if (mm[i] && mm[i] <= nearest + 40) { sum += (float)(i % 8); n++; }   // 同一個物體：最近點後方 4 cm 內
    out_.side = sideOf(sum / (float)n / 7.0f, out_.side);
  }
  return out_;
}

Temp readTemp(const int16_t t[768]) {
  Temp r;
  int16_t h1 = TEMP_INVALID, h2 = TEMP_INVALID, c1 = 32767, c2 = 32767;
  for (int i = 0; i < 768; i++) {
    int16_t v = t[i];
    if (v == TEMP_INVALID) continue;
    if (v > h1) { h2 = h1; h1 = v; } else if (v > h2) h2 = v;
    if (v < c1) { c2 = c1; c1 = v; } else if (v < c2) c2 = v;
  }
  if (h2 == TEMP_INVALID) return r;      // 有效像素不到 2 個
  // 熱區中心：比第 2 熱低 2 °C 以內的像素
  float sum = 0;
  int n = 0;
  for (int i = 0; i < 768; i++)
    if (t[i] != TEMP_INVALID && t[i] >= h2 - 200 && t[i] <= h2) { sum += (float)(i % 32); n++; }
  r.hot = h2;
  r.cold = c2;
  r.hotSide = sideOf(sum / (float)n / 31.0f, MIDDLE);
  return r;
}

}  // namespace ts
