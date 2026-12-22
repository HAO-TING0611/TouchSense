// 感測資料判讀：距離與方位、溫度、尖銳物。座標都是畫面座標（PROTOCOL.md 第 7.9 節，index 0 = 左上）。
#pragma once
#include "protocol.h"

namespace ts {

enum Side : uint8_t { LEFT, MIDDLE, RIGHT };

constexpr uint16_t DIST_NONE = 0xFFFF;     // 沒有目標
constexpr uint16_t NAV_MAX_MM = 800;       // 輔助抓取的範圍 5–80 cm

struct Nav {
  uint16_t mm = DIST_NONE;                 // 最近距離（最近 3 幀的中位數）
  Side side = MIDDLE;
};

class NavFilter {
 public:
  Nav update(const uint16_t mm[64]);       // 0 = 無效區塊
 private:
  uint16_t hist_[3] = {DIST_NONE, DIST_NONE, DIST_NONE};
  uint8_t at_ = 0;
  Nav out_;
};

struct Temp {
  int16_t hot = TEMP_INVALID, cold = TEMP_INVALID;   // °C × 100
  Side hotSide = MIDDLE;
};
// 取第 2 熱與第 2 冷的像素：單一壞點或讀取雜訊不會變成警示
Temp readTemp(const int16_t c100[768]);

// 越過門檻成立，退回 hyst 以上才解除（第 9.2 節）
inline bool above(bool was, int32_t v, int32_t limit, int32_t hyst) { return was ? v > limit - hyst : v >= limit; }
inline bool below(bool was, int32_t v, int32_t limit, int32_t hyst) { return was ? v < limit + hyst : v <= limit; }

// 最近 3 筆視覺結果中 2 筆危險就成立，3 筆都沒有才解除
class HazardVote {
 public:
  void add(HazardClass c) { h_[at_] = c; at_ = (uint8_t)((at_ + 1) % 3); if (c) cls = c; update(); }
  void clear() { h_[0] = h_[1] = h_[2] = HAZ_NONE; active = false; }
  bool active = false;
  HazardClass cls = HAZ_NONE;
 private:
  void update() {
    int n = (h_[0] != 0) + (h_[1] != 0) + (h_[2] != 0);
    active = active ? n > 0 : n >= 2;
  }
  HazardClass h_[3] = {HAZ_NONE, HAZ_NONE, HAZ_NONE};
  uint8_t at_ = 0;
};

}  // namespace ts
