// 震動語彙（暫定值，等震動預實驗後再改）。短震 150 ms、長震 500 ms：ERM 啟停要 30–50 ms。
#include "haptic.h"

namespace ts {

static const uint16_t S = 150, L = 500;
// 輔助抓取一下 200 ms、和警示同樣出力。原本 150 ms、70 %，2026-12-21 實機完全感覺不到。
// 一次只震一顆，警示是六顆一起，所以還是分得出來。
static const uint16_t G = 200;

static Phrase make(uint8_t pattern, uint8_t prio, uint8_t detail, uint8_t strength = 255) {
  Phrase p;
  p.pattern = pattern;
  p.prio = prio;
  p.detail = detail;
  p.strength = strength;
  return p;
}

Phrase phraseFault() {                          // 6 顆加蜂鳴器，長震
  Phrase p = make(PAT_SYSTEM_FAULT, 0, 0);
  p.buzzer = true;
  p.add(M_ALL, L, 500);
  return p;
}

Phrase phraseAlert(AlertKind k) {
  Phrase p = make(PAT_DANGER, 1, k);
  switch (k) {
    case ALERT_SHARP:                           // 三短一長
      p.add(M_ALL, S, S); p.add(M_ALL, S, S); p.add(M_ALL, S, S); p.add(M_ALL, L, L);
      break;
    case ALERT_HOT_WARN:                        // 兩長
      p.add(M_ALL, L, 250); p.add(M_ALL, L, 1000);
      break;
    case ALERT_HOT_STRONG:                      // 兩長，停頓更短
      p.add(M_ALL, L, 250); p.add(M_ALL, L, 400);
      break;
    case ALERT_COLD:                            // 一長兩短
      p.add(M_ALL, L, S); p.add(M_ALL, S, S); p.add(M_ALL, S, 1000);
      break;
    default:                                    // 低電量時保留的距離警示：腕側一長
      p.add(M_WRIST, L, 1000);
  }
  return p;
}

Phrase phraseNotice(Notice n, uint8_t battStage) {
  switch (n) {
    case N_SHUTDOWN: {                          // 腕側三長加蜂鳴器
      Phrase p = make(PAT_SHUTDOWN_IMMINENT, 2, n);
      p.buzzer = true;
      for (int i = 0; i < 3; i++) p.add(M_WRIST, L, 250);
      return p;
    }
    case N_CLEARED: {                           // 腕側中間一長
      Phrase p = make(PAT_ALERT_CLEARED, 2, n);
      p.add(M_WRIST_M, L, 300);
      return p;
    }
    case N_BATTERY: {                           // 腕側左右一長，再依階段數短震
      Phrase p = make(PAT_BATT_STAGE, 2, n);
      p.add(M_WRIST_L | M_WRIST_R, L, 250);
      for (int i = 0; i < battStage && i < 3; i++) p.add(M_WRIST_L | M_WRIST_R, S, S);
      p.step[p.n - 1].offMs = 300;
      return p;
    }
    case N_LINK: {                              // 腕側三顆輪流
      Phrase p = make(PAT_LINK_DEGRADED, 2, n);
      p.add(M_WRIST_L, S, 100); p.add(M_WRIST_M, S, 100); p.add(M_WRIST_R, S, 300);
      return p;
    }
    case N_MODE_ON: {                           // 腕側中間一短
      Phrase p = make(PAT_MODE_CONFIRM, 2, n);
      p.add(M_WRIST_M, S, 350);
      return p;
    }
    default: {                                  // 腕側中間兩短
      Phrase p = make(PAT_MODE_CONFIRM, 2, n);
      p.add(M_WRIST_M, S, S); p.add(M_WRIST_M, S, 300);
      return p;
    }
  }
}

Phrase phraseNav(const Nav& nav, bool near, bool unconfirmed) {
  if (nav.mm > NAV_MAX_MM) return Phrase();
  uint16_t gap = near ? 150 : nav.mm <= 300 ? 300 : 600;
  uint8_t tip = nav.side == LEFT ? M_TIP_L : nav.side == RIGHT ? M_TIP_R : M_TIP_M;
  if (near && unconfirmed) {                    // 安全規則 4：沒經過視覺確認的近物，多一下腕側脈衝
    Phrase p = make(PAT_UNKNOWN_OBJECT, 3, nav.side);
    p.add(tip, G, gap);
    p.add(M_WRIST_M, G, gap);
    return p;
  }
  Phrase p = make(PAT_NAV, 3, nav.side);
  p.add(tip, G, gap);
  return p;
}

Phrase phraseTemp(const Temp& t, int32_t hotWarn) {
  const int32_t from = 2800;                    // 28 °C 以下不震，免得一直對著室溫震
  if (t.hot == TEMP_INVALID || t.hot < from) return Phrase();
  int32_t span = hotWarn > from ? hotWarn - from : 1;
  int32_t level = 130 + 125 * (t.hot - from) / span;
  Phrase p = make(PAT_TEMP, 3, t.hotSide, (uint8_t)(level > 255 ? 255 : level));
  p.add(t.hotSide == LEFT ? M_WRIST_L : t.hotSide == RIGHT ? M_WRIST_R : M_WRIST_M, 100, 0);   // 連續震，每 100 ms 更新強度
  return p;
}

}  // namespace ts
