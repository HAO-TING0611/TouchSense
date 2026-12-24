// 震動語彙（暫定值，等震動預實驗後再改）。短震 150 ms、長震 500 ms：ERM 啟停要 30–50 ms。
// 每一步是 {馬達, 震多久, 停多久}（ms）
#include "haptic.h"
#include <initializer_list>

namespace ts {

static const uint16_t S = 150, L = 500;
// 輔助抓取一下 200 ms、和警示同樣出力。原本 150 ms、70 %，2026-12-21 實機完全感覺不到。
// 一次只震一顆，警示是四顆一起，所以還是分得出來。
static const uint16_t G = 200;

static Phrase make(uint8_t pattern, uint8_t prio, uint8_t detail, std::initializer_list<Step> steps) {
  Phrase p;
  p.pattern = pattern;
  p.prio = prio;
  p.detail = detail;
  for (const Step& s : steps) p.add(s);
  return p;
}

// 偏左、偏右時震那一邊的馬達，在中間時震 middle
static uint8_t motorAt(Side side, uint8_t middle) { return side == MIDDLE ? middle : (uint8_t)(side == LEFT ? M_LEFT : M_RIGHT); }

Phrase phraseFault() {                          // 全部加蜂鳴器，長震
  Phrase p = make(PAT_SYSTEM_FAULT, 0, 0, {{M_ALL, L, 500}});
  p.buzzer = true;
  return p;
}

Phrase phraseAlert(AlertKind k) {
  switch (k) {
    case ALERT_SHARP:      return make(PAT_DANGER, 1, k, {{M_ALL, S, S}, {M_ALL, S, S}, {M_ALL, S, S}, {M_ALL, L, L}});   // 三短一長
    case ALERT_HOT_WARN:   return make(PAT_DANGER, 1, k, {{M_ALL, L, 250}, {M_ALL, L, 1000}});                            // 兩長
    case ALERT_HOT_STRONG: return make(PAT_DANGER, 1, k, {{M_ALL, L, 250}, {M_ALL, L, 400}});                             // 兩長，停頓更短
    case ALERT_COLD:       return make(PAT_DANGER, 1, k, {{M_ALL, L, S}, {M_ALL, S, S}, {M_ALL, S, 1000}});               // 一長兩短
    default:               return make(PAT_DANGER, 1, k, {{M_SIDES | M_BACK, L, 1000}});                                  // 低電量時保留的距離警示：左、右、後一長
  }
}

Phrase phraseNotice(Notice n, uint8_t battStage) {
  Phrase p;
  switch (n) {
    case N_SHUTDOWN:                            // 左、右、後三長加蜂鳴器
      p = make(PAT_SHUTDOWN_IMMINENT, 2, n, {{M_SIDES | M_BACK, L, 250}, {M_SIDES | M_BACK, L, 250}, {M_SIDES | M_BACK, L, 250}});
      p.buzzer = true;
      return p;
    case N_BATTERY:                             // 左右一長，再依階段數短震
      p = make(PAT_BATT_STAGE, 2, n, {{M_SIDES, L, 250}});
      for (int i = 0; i < battStage && i < 3; i++) p.add({M_SIDES, S, S});
      p.step[p.n - 1].offMs = 300;
      return p;
    case N_CLEARED: return make(PAT_ALERT_CLEARED, 2, n, {{M_BACK, L, 300}});                                       // 後面一長
    case N_LINK:    return make(PAT_LINK_DEGRADED, 2, n, {{M_LEFT, S, 100}, {M_BACK, S, 100}, {M_RIGHT, S, 300}});   // 左、後、右輪流
    case N_MODE_ON: return make(PAT_MODE_CONFIRM, 2, n, {{M_BACK, S, 350}});                                        // 後面一短
    default:        return make(PAT_MODE_CONFIRM, 2, n, {{M_BACK, S, S}, {M_BACK, S, 300}});                        // 後面兩短
  }
}

Phrase phraseNav(const Nav& nav, bool near, bool unconfirmed) {
  if (nav.mm > NAV_MAX_MM) return Phrase();
  uint16_t gap = near ? 150 : nav.mm <= 300 ? 300 : 600;
  uint8_t motor = motorAt(nav.side, M_FRONT);
  if (near && unconfirmed)                      // 安全規則 4：沒經過視覺確認的近物，後面多震一下
    return make(PAT_UNKNOWN_OBJECT, 3, nav.side, {{motor, G, gap}, {M_BACK, G, gap}});
  return make(PAT_NAV, 3, nav.side, {{motor, G, gap}});
}

Phrase phraseTemp(const Temp& t, int32_t hotWarn) {
  const int32_t from = 2800;                    // 28 °C 以下不震，免得一直對著室溫震
  if (t.hot == TEMP_INVALID || t.hot < from) return Phrase();
  int32_t span = hotWarn > from ? hotWarn - from : 1;
  // 130 約是 1.5 V，低於規格書保證轉得起來的電壓（MOTOR_START_MV），剛開始變熱時馬達可能不動：等用 ramp 量過再改
  int32_t level = 130 + 125 * (t.hot - from) / span;
  Phrase p = make(PAT_TEMP, 3, t.hotSide, {{motorAt(t.hotSide, M_BACK), 100, 0}});   // 連續震，每 100 ms 更新強度
  p.strength = (uint8_t)(level > 255 ? 255 : level);
  return p;
}

}  // namespace ts
