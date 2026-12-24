#include "sense.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>

namespace ts {

static uint16_t median3(uint16_t a, uint16_t b, uint16_t c) {
  uint16_t lo = a < b ? a : b, hi = a < b ? b : a;
  return c < lo ? lo : c > hi ? hi : c;
}

// 視線的斜率（tan）只有固定幾種，開機時算好，每幀查表。一格 5.625° = 0.0981748 rad
struct RayTable {
  float half[16];                                // 每半格一個，−3.5 到 +4 格
  float yawed[8];                                // 每欄中心，已加上 ToF 朝左歪的角度
  RayTable() {
    for (int i = 0; i < 16; i++) half[i] = tanf((i * 0.5f - 3.5f) * 0.0981748f);
    for (int i = 0; i < 8; i++) yawed[i] = tanf((i - 3.5f) * 0.0981748f + TOF_YAW_DEG * 0.0174533f);
  }
};
static const RayTable RAY;
static float raySlope(float cell) { return RAY.half[(int)(cell * 2 + 7)]; }   // cell：−3.5 到 +4，半格為單位

// 分左、中、右，並加一點遲滯，目標在交界時不會一直跳
static Side sideOf(float pos, Side was) {        // pos：0 = 最左，1 = 最右
  float l = was == LEFT ? 0.40f : 0.34f, r = was == RIGHT ? 0.60f : 0.66f;
  return pos < l ? LEFT : pos > r ? RIGHT : MIDDLE;
}

// 1/距離 在畫面上是線性的：平面 = a·x + b·y + c（x、y 是視線的斜率）。最小平方解，解不出來回傳 false
static bool fitPlane(const uint16_t mm[64], const bool use[64], float s[3]) {
  float m[3][4] = {};
  for (int i = 0; i < 64; i++) {
    if (!use[i]) continue;
    const float v[4] = {raySlope(i % 8 - 3.5f), raySlope(i / 8 - 3.5f), 1.0f, 1.0f / mm[i]};
    for (int r = 0; r < 3; r++) for (int c = 0; c < 4; c++) m[r][c] += v[r] * v[c];
  }
  for (int k = 0; k < 3; k++) {
    int best = k;
    for (int r = k + 1; r < 3; r++) if (fabsf(m[r][k]) > fabsf(m[best][k])) best = r;
    if (fabsf(m[best][k]) < 1e-6f) return false;
    for (int c = 0; c < 4; c++) { float t = m[k][c]; m[k][c] = m[best][c]; m[best][c] = t; }
    for (int r = 0; r < 3; r++) {
      if (r == k) continue;
      float f = m[r][k] / m[k][k];
      for (int c = k; c < 4; c++) m[r][c] -= f * m[k][c];
    }
  }
  for (int k = 0; k < 3; k++) s[k] = m[k][3] / m[k][k];
  return true;
}

void dropTable(uint16_t mm[64]) {
  bool alone[8] = {};
  for (int x = 0; x < 8; x++) {
    alone[x] = mm[56 + x] != 0;
    for (int c = x ? x - 1 : 0; c <= x + 1 && c < 8; c++)
      if (mm[48 + c] && abs((int)mm[48 + c] - (int)mm[56 + x]) <= 40) alone[x] = false;
  }
  for (int x = 0; x < 8; x++) if (alone[x]) mm[56 + x] = 0;

  bool use[64] = {};
  for (int i = 40; i < 56; i++) use[i] = mm[i] && mm[i] < NAV_MAX_MM;
  float s[3];
  int n = 0;
  for (int pass = 0; pass <= 3; pass++) {          // 每次拿掉偏離平面 12 % 以上的格子再算
    n = 0;
    for (int i = 40; i < 56; i++) n += use[i];
    if (n < 10) return;
    if (pass == 3) break;
    if (!fitPlane(mm, use, s)) return;
    for (int i = 40; i < 56; i++) {
      float q = mm[i] ? 1.0f / mm[i] : 0;
      use[i] = mm[i] && mm[i] < NAV_MAX_MM &&
               fabsf(s[0] * raySlope(i % 8 - 3.5f) + s[1] * raySlope(i / 8 - 3.5f) + s[2] - q) < 0.12f * q;
    }
  }
  if (s[1] < 0.75f * sqrtf(s[0] * s[0] + s[1] * s[1] + s[2] * s[2])) return;   // 不是往前延伸的平面：牆、箱子、手掌
  for (int i = 0; i < 64; i++) {
    if (!mm[i]) continue;
    float q = s[0] * raySlope(i % 8 - 3.5f) + s[1] * raySlope(i / 8 - 3.0f) + s[2];   // 每格的下緣，那裡的桌面最近
    if (q > 0 && 1.0f / mm[i] <= q * 1.1f) mm[i] = 0;
  }
}

Nav NavFilter::update(const uint16_t raw[64]) {
  uint16_t mm[64];
  memcpy(mm, raw, sizeof mm);
  dropTable(mm);
  // 桌面和牆交界的格子會混出比物體還近的假距離，而且都在下半部。所以先看上半部；下半部要近很多（6 成以內）才算數。
  // 代價：矮的東西如果只在下半部、又沒有比後面的東西近很多，會等手靠近或往下指才提示
  uint16_t upper = DIST_NONE, lower = DIST_NONE;
  for (int i = 0; i < 64; i++) {
    uint16_t& half = i < 32 ? upper : lower;
    if (mm[i] && mm[i] < half) half = mm[i];
  }
  const bool low = upper == DIST_NONE || lower < 0.6f * upper;
  const uint16_t nearest = low ? lower : upper;
  hist_[at_] = nearest;
  at_ = (uint8_t)((at_ + 1) % 3);
  out_.mm = median3(hist_[0], hist_[1], hist_[2]);
  if (nearest != DIST_NONE) {
    // 同一個物體：和最近點差 2 cm 內，而且連在一起。只看距離的話，緊貼在後面的牆也會算進來，左右就偏了。
    // 物體邊緣的格子會混到背景而偏遠，不算
    bool same[64] = {};
    for (int i = low ? 32 : 0; i < 64; i++) if (mm[i] == nearest) { same[i] = true; break; }
    for (bool more = true; more;) {
      more = false;
      for (int i = 0; i < 64; i++) {
        if (same[i] || !mm[i] || mm[i] > nearest + 20 || mm[i] + 20 < nearest) continue;
        int row = i / 8, col = i % 8;
        if ((col > 0 && same[i - 1]) || (col < 7 && same[i + 1]) || (row > 0 && same[i - 8]) || (row < 7 && same[i + 8])) same[i] = more = true;
      }
    }
    float sum = 0;
    int n = 0;
    for (int i = 0; i < 64; i++) {
      if (!same[i]) continue;
      sum += TOF_X_MM + mm[i] * RAY.yawed[i % 8];
      n++;
    }
    float x = sum / (float)n;
    x_ = seen_ ? x_ + 0.25f * (x - x_) : x;                       // 約 0.3 秒的平滑，單一幀的雜訊不會讓左右一直換
    seen_ = true;
    float l = out_.side == LEFT ? -SIDE_MM + 8 : -SIDE_MM, r = out_.side == RIGHT ? SIDE_MM - 8 : SIDE_MM;
    out_.side = x_ < l ? LEFT : x_ > r ? RIGHT : MIDDLE;
  } else {
    seen_ = false;
  }
  return out_;
}

void dropWindowGlare(uint16_t mm[64]) {
  int above = 0;
  for (int i = 0; i < 32; i++) above += mm[i] && mm[i] < 200;
  if (above >= 3) return;
  bool glare[64] = {};
  for (int i = 32; i < 64; i++) glare[i] = mm[i] && mm[i] < 60;
  for (int i = 32; i < 64; i++) {
    if (!mm[i] || mm[i] >= 200) continue;
    bool drop = false;
    for (int y = i / 8 - 1; y <= i / 8 + 1; y++)
      for (int x = i % 8 - 1; x <= i % 8 + 1; x++)
        if (y >= 4 && y < 8 && x >= 0 && x < 8 && glare[y * 8 + x]) drop = true;
    if (drop) mm[i] = 0;
  }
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
