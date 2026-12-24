#include "sense.h"
#include <math.h>
#include <algorithm>
#include <stdlib.h>
#include <string.h>

namespace ts {

uint16_t Median3::add(uint16_t mm) {
  h_[at_] = mm;
  at_ = (uint8_t)((at_ + 1) % 3);
  return std::max(std::min(h_[0], h_[1]), std::min(std::max(h_[0], h_[1]), h_[2]));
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
static float across(int i) { return RAY.half[i % 8 * 2]; }                      // 第 i 格中心的左右斜率
static float down(int i, int half = 0) { return RAY.half[i / 8 * 2 + half]; }   // 上下斜率；half = 1 是這一格的下緣

// x：離手中心幾 mm，負 = 左。原本在哪一側就多留 8 mm，目標在交界時不會一直跳
static Side sideAt(float x, Side was) {
  float l = was == LEFT ? -SIDE_MM + 8 : -SIDE_MM, r = was == RIGHT ? SIDE_MM - 8 : SIDE_MM;
  return x < l ? LEFT : x > r ? RIGHT : MIDDLE;
}

// 給 sideAt 的 x：平均位置在 x、從 lo 到 hi 的東西。感測器裝在拇指側，正前方的牆只看得到偏左的一段，中心也就偏左。
// 所以比中間那一段（±35 mm）寬的東西要扣掉多出來的寬度：整個都在手中心的同一邊，才算左或右
static float offCenter(float x, float lo, float hi) {
  const float extra = (hi - lo) / 2 - SIDE_MM, mid = (lo + hi) / 2;
  if (extra <= 0) return x;
  if (fabsf(mid) < fabsf(x)) x = mid;      // 牆只要斜一點，一樣近的格子就集中在一邊，平均會比兩端的中間更偏
  return x < 0 ? std::min(0.0f, x + extra) : std::max(0.0f, x - extra);
}

// 1/距離 在畫面上是線性的：平面 = a·x + b·y + c（x、y 是視線的斜率）。最小平方解，解不出來回傳 false
static bool fitPlane(const uint16_t mm[64], const bool use[64], float s[3]) {
  float m[3][4] = {};
  for (int i = 0; i < 64; i++) {
    if (!use[i]) continue;
    const float v[4] = {across(i), down(i), 1.0f, 1.0f / mm[i]};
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

// 最下面一列要和上一列看到同樣的東西才算數：那一列最容易讀到窗口邊緣，一直像是有東西在 15 cm 內
static void dropWindowEdge(uint16_t mm[64]) {
  bool alone[8] = {};
  for (int x = 0; x < 8; x++) {
    alone[x] = mm[56 + x] != 0;
    for (int c = x ? x - 1 : 0; c <= x + 1 && c < 8; c++)
      if (mm[48 + c] && abs((int)mm[48 + c] - (int)mm[56 + x]) <= 40) alone[x] = false;
  }
  for (int x = 0; x < 8; x++) if (alone[x]) mm[56 + x] = 0;
}

void dropTable(uint16_t mm[64]) {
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
               fabsf(s[0] * across(i) + s[1] * down(i) + s[2] - q) < 0.12f * q;
    }
  }
  if (s[1] < 0.75f * sqrtf(s[0] * s[0] + s[1] * s[1] + s[2] * s[2])) return;   // 不是往前延伸的平面：牆、箱子、手掌
  for (int i = 0; i < 64; i++) {
    if (!mm[i]) continue;
    float q = s[0] * across(i) + s[1] * down(i, 1) + s[2];   // 每格的下緣，那裡的桌面最近
    if (q > 0 && 1.0f / mm[i] <= q * 1.1f) mm[i] = 0;
  }
}

Nav NavFilter::update(const uint16_t raw[64]) {
  uint16_t mm[64], any = DIST_NONE;
  memcpy(mm, raw, sizeof mm);
  dropWindowEdge(mm);
  for (uint16_t v : mm) if (v && v < any) any = v;
  out_.anyMm = any_.add(any);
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
  out_.mm = near_.add(nearest);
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
    float sum = 0, lo = INFINITY, hi = -INFINITY;
    int n = 0;
    for (int i = 0; i < 64; i++) {
      if (!same[i]) continue;
      const float at = TOF_X_MM + mm[i] * RAY.yawed[i % 8];
      sum += at;
      n++;
      if (i < 32 || low) {                                        // 寬度只看決定的那一半：瓶子下面會連著一樣遠的一排桌面
        lo = std::min(lo, at);
        hi = std::max(hi, at);
      }
    }
    const float x = offCenter(sum / (float)n, lo, hi);
    x_ = seen_ ? x_ + 0.25f * (x - x_) : x;                       // 約 0.3 秒的平滑，單一幀的雜訊不會讓左右一直換
    seen_ = true;
    out_.side = sideAt(x_, out_.side);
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

Temp readTemp(const int16_t t[768], Side was, uint16_t mm) {
  Temp r;
  int16_t h1 = TEMP_INVALID, h2 = TEMP_INVALID, c1 = 32767, c2 = 32767;
  for (int i = 0; i < 768; i++) {
    int16_t v = t[i];
    if (v == TEMP_INVALID) continue;
    if (v > h1) { h2 = h1; h1 = v; } else if (v > h2) h2 = v;
    if (v < c1) { c2 = c1; c1 = v; } else if (v < c2) c2 = v;
  }
  if (h2 == TEMP_INVALID) return r;      // 有效像素不到 2 個
  // 熱區：比第 2 熱低 2 °C 以內的像素
  int perCol[32] = {}, sum = 0, n = 0;
  for (int i = 0; i < 768; i++) {
    if (t[i] == TEMP_INVALID || t[i] < h2 - 200 || t[i] > h2) continue;
    perCol[i % 32]++;
    sum += i % 32;
    n++;
  }
  // 兩端各略過最外側的一成再加 2 個：旁邊一兩個一樣熱的像素，不會讓杯子變得和鍋子一樣寬。50 公分外的杯子只有幾個像素
  const int outer = std::min(n / 10 + 2, (n - 1) / 2);
  int lo = 0, hi = 31;
  for (int skip = outer; (skip -= perCol[lo]) >= 0;) lo++;
  for (int skip = outer; (skip -= perCol[hi]) >= 0;) hi--;
  r.hot = h2;
  r.cold = c2;
  const uint16_t away = mm == DIST_NONE ? HEAT_UNKNOWN_MM : std::max(mm, HEAT_MIN_MM);
  auto at = [away](float col) { return THERMAL_X_MM + away * tanf((col - 15.5f) * THERMAL_COL_DEG * 0.0174533f); };
  r.hotSide = sideAt(offCenter(at((float)sum / (float)n), at((float)lo), at((float)hi)), was);
  return r;
}

}  // namespace ts
