// 感測資料判讀：距離與方位、溫度、尖銳物。座標都是畫面座標（PROTOCOL.md 第 7.9 節，index 0 = 左上）。
#pragma once
#include "protocol.h"

namespace ts {

enum Side : uint8_t { LEFT, MIDDLE, RIGHT };

constexpr uint16_t DIST_NONE = 0xFFFF;     // 沒有目標
constexpr uint16_t NAV_MAX_MM = 800;       // 輔助抓取的範圍 5–80 cm

// ToF 相對手中心的位置（右手、手背朝上，負 = 拇指側 = 左）：設計值 36 mm。角度是 2026-12-24 扶正感測頭後，用一次放在正前方的瓶子量的，
// 是暫時值：感測頭扭動、ToF 重插或換外殼後都要重量
constexpr float TOF_X_MM = -36.0f, TOF_YAW_DEG = -1.0f;
constexpr float SIDE_MM = 35.0f;           // 物體中心離手中心超過這個距離才算左或右；比這一段寬的東西見 sense.cpp 的 offCenter
// 熱像也在拇指側同樣遠的地方。24 欄看 75°，一欄 3.125°。熱的東西至少算 10 cm 遠，不知道多遠時當作 30 cm
constexpr float THERMAL_X_MM = TOF_X_MM, THERMAL_COL_DEG = 3.125f;
constexpr uint16_t HEAT_MIN_MM = 100, HEAT_UNKNOWN_MM = 300;

struct Nav {
  uint16_t mm = DIST_NONE;                 // 最近距離（最近 3 幀的中位數）
  uint16_t anyMm = DIST_NONE;              // 同上，但連桌面和桌上的東西也算：只給尖銳物警示用
  Side side = MIDDLE;
};

// 最近 3 個距離的中位數：單獨一幀的雜訊不算
class Median3 {
 public:
  uint16_t add(uint16_t mm);
 private:
  uint16_t h_[3] = {DIST_NONE, DIST_NONE, DIST_NONE};
  uint8_t at_ = 0;
};

class NavFilter {
 public:
  Nav update(const uint16_t mm[64]);       // 0 = 無效區塊
 private:
  Median3 near_, any_;
  bool seen_ = false;
  float x_ = 0;                            // 平滑後的 offCenter：離手中心幾 mm，負 = 左
  Nav out_;
};

struct Temp {
  int16_t hot = TEMP_INVALID, cold = TEMP_INVALID;   // °C × 100
  Side hotSide = MIDDLE;
};
// 熱像模組轉了 90° 時：原始順序第 i 個像素放到畫面的哪一格；-1 = 在裁掉的上下邊緣。第 0–3、28–31 欄沒有資料
inline int thermalUpright(int i) {
  int x = i / 32 + 4, y = i % 32 - 4;
  return y >= 0 && y < 24 ? y * 32 + x : -1;
}

// 丟掉下半部（第 4–7 列）的窗口反光：60 mm 以下的格子，以及緊鄰它們、200 mm 以下的格子。
// 上半部有 3 格以上在 200 mm 內 = 真的有東西靠近，全部保留。代價：只從下方靠近、20 cm 內的東西可能看不到
void dropWindowGlare(uint16_t mm[64]);

// 找最近物體之前，先拿掉下方的桌面：第 5、6 列（從 0 算）的讀值排成一個往前延伸的平面時，平面上和平面下的格子都設成 0。
// 代價：平放在桌上、很矮的東西會和桌面一起被拿掉。只改 mm 這一份，送給手機的距離圖不受影響
void dropTable(uint16_t mm[64]);

// 取第 2 熱與第 2 冷的像素：單一壞點或讀取雜訊不會變成警示。
// 熱區的左右和距離一樣從手中心算，所以要知道它多遠：mm = 目前引導的距離，DIST_NONE = 不知道。App 有一樣的規則（link/Heat.kt）
Temp readTemp(const int16_t c100[768], Side was = MIDDLE, uint16_t mm = DIST_NONE);

// 越過門檻成立，退回 hyst 以上才解除（第 9.2 節）。hyst 是 0 時，剛好在門檻上算成立
inline bool above(bool was, int32_t v, int32_t limit, int32_t hyst) { return v >= limit || (was && v > limit - hyst); }
inline bool below(bool was, int32_t v, int32_t limit, int32_t hyst) { return v <= limit || (was && v < limit + hyst); }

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
