// 仲裁器：P0 異常 > P1 危險 > P2 一次性告知 > P3 常態回饋（專題筆記 5.5、5.6、5.8）
#include "haptic.h"

namespace ts {

static uint16_t keyOf(const Phrase& p) { return (uint16_t)(p.pattern << 8 | p.detail); }

bool Arbiter::faultDue(uint32_t now) const {
  return fault_ && (faultPlayed_ < FAULT_REPEAT || now - faultAt_ >= FAULT_REMIND_MS);
}

uint8_t Arbiter::topPrio(uint32_t now, const ArbiterIn& in) const {
  if (faultDue(now)) return 0;
  if (in.alerts) return 1;
  if (pending_) return 2;
  return in.background.n ? 3 : PRIO_NONE;
}

Phrase Arbiter::pick(uint32_t now, const ArbiterIn& in) const {
  switch (topPrio(now, in)) {
    case 0: return phraseFault();
    case 1:                                     // 同時有多種危險就輪流播
      for (int i = 1; i < ALERT_KINDS; i++) {
        uint8_t k = (uint8_t)((lastAlert_ + i - 1) % (ALERT_KINDS - 1) + 1);
        if (in.alerts & (1 << k)) return phraseAlert((AlertKind)k);
      }
      return Phrase();
    case 2:
      for (uint8_t n = 0; n < NOTICES; n++)
        if (pending_ & (1 << n)) return phraseNotice((Notice)n, in.battStage);
      return Phrase();
    case 3: return in.background;
    default: return Phrase();
  }
}

void Arbiter::drop() {
  lastKey_ = keyOf(cur_);
  cur_ = Phrase();
}

void Arbiter::finish(uint32_t now) {
  if (cur_.prio == 0) {
    if (faultPlayed_ < FAULT_REPEAT) faultPlayed_++;
    faultAt_ = now;
  }
  if (cur_.prio == 2 && !again_) pending_ &= (uint8_t)~(1 << cur_.detail);   // 播完才算告知過；被搶占的會重播
  drop();
}

void Arbiter::stopAlerts(uint8_t alerts) {
  if (cur_.prio == 1 && (alerts & (1 << cur_.detail))) cut_ = true;
}

uint8_t Arbiter::tick(uint32_t now, const ArbiterIn& in) {
  if ((in.fault & ~fault_) || !in.fault) faultPlayed_ = 0;       // 又壞了一顆也要重新告知
  fault_ = in.fault;
  if (in.mute) {
    if (cur_.n) drop();
    return 0;
  }
  if (cur_.n && (now - t0_ >= cur_.length() || (cut_ && now - t0_ >= MIN_SHOW_MS))) finish(now);
  // 又多了一種危險：不等目前這一種最後的長停頓走完
  if (cur_.prio == 1 && (in.alerts & ~known_) && now - lastOn_ >= SILENCE_MS && now - t0_ + cur_.step[cur_.n - 1].offMs >= cur_.length()) finish(now);
  if (cur_.n && topPrio(now, in) < cur_.prio) drop();            // 被更高優先的事件搶占
  // 常態回饋的間隔變短了（例如物體突然靠近）：不等原本的長間隔走完
  if (cur_.prio == 3 && in.background.n && cur_.step[0].offMs > in.background.step[0].offMs &&
      now - lastOn_ >= in.background.step[0].offMs && now - t0_ >= cur_.step[0].onMs)
    finish(now);
  if (!cur_.n) {
    Phrase next = pick(now, in);
    if (!next.n) return 0;
    if (everOn_ && keyOf(next) != lastKey_ && now - lastOn_ < SILENCE_MS) return 0;   // 換樣式先靜默 100 ms
    cur_ = next;
    t0_ = now;
    cut_ = again_ = false;
    known_ = in.alerts;
    count_++;
    if (cur_.prio == 1) lastAlert_ = cur_.detail;
  }
  uint32_t t = now - t0_;
  for (int i = 0; i < cur_.n; i++) {
    if (t < cur_.step[i].onMs) {
      lastOn_ = now;
      everOn_ = true;
      return cur_.step[i].motors;
    }
    t -= cur_.step[i].onMs;
    if (t < cur_.step[i].offMs) return 0;
    t -= cur_.step[i].offMs;
  }
  return 0;
}

}  // namespace ts
