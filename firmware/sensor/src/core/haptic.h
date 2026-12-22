// 震動語彙與仲裁器。
// 每個樣式拆成「一個循環」（Phrase）：仲裁器每次只挑一個循環來播，所以任何時刻最多只有一組樣式（安全規則 5）。
#pragma once
#include "protocol.h"
#include "sense.h"

namespace ts {

// 馬達位元：手背朝上、右手，拇指側在左
enum : uint8_t {
  M_WRIST_L = 0x01, M_WRIST_M = 0x02, M_WRIST_R = 0x04, M_TIP_L = 0x08, M_TIP_M = 0x10, M_TIP_R = 0x20,
  M_WRIST = 0x07, M_ALL = 0x3F,
};

struct Step { uint8_t motors; uint16_t onMs, offMs; };

struct Phrase {
  uint8_t pattern = PAT_NONE;
  uint8_t prio = PRIO_NONE;
  uint8_t detail = 0;        // 同一個樣式之下的細分（AlertKind、距離段…），用來判斷「是不是換了一件事」
  uint8_t strength = 255;    // 相對強度，255 = 用到上限
  bool buzzer = false;
  uint8_t n = 0;
  Step step[8] = {};
  void add(uint8_t motors, uint16_t onMs, uint16_t offMs) { if (n < 8) step[n++] = Step{motors, onMs, offMs}; }
  uint32_t length() const { uint32_t t = 0; for (int i = 0; i < n; i++) t += (uint32_t)step[i].onMs + step[i].offMs; return t; }
};

// 一次性告知（P2）。數字越小越先播。
enum Notice : uint8_t { N_SHUTDOWN, N_CLEARED, N_BATTERY, N_LINK, N_MODE_ON, N_MODE_OFF, NOTICES };

// ---- 震動語彙（vocab.cpp）：預實驗之後只改那個檔案
Phrase phraseFault();
Phrase phraseAlert(AlertKind k);
Phrase phraseNotice(Notice n, uint8_t battStage);
Phrase phraseNav(const Nav& nav, bool near, bool unconfirmed);          // 超出範圍時回傳空的
Phrase phraseTemp(const Temp& t, int32_t hotWarn);                      // 不夠熱時回傳空的

struct ArbiterIn {
  bool mute = false;            // INIT、TEST、關機後：完全不輸出
  bool fault = false;           // P0
  uint8_t alerts = 0;           // P1：1 << AlertKind
  uint8_t battStage = 0;
  Phrase background;            // P3：phraseNav 或 phraseTemp 的結果
};

class Arbiter {
 public:
  void notify(Notice n) { pending_ |= (uint8_t)(1 << n); }
  void cancel(Notice n) { pending_ &= (uint8_t)~(1 << n); }
  void stopAlerts(uint8_t alerts);                 // 使用者關掉功能：正在播的那項警示滿 500 ms 就停，不播完整個循環
  bool pending(Notice n) const { return pending_ & (1 << n); }

  // 回傳現在該動的馬達遮罩；強度與蜂鳴器看 current()
  uint8_t tick(uint32_t now, const ArbiterIn& in);
  const Phrase& current() const { return cur_; }   // 沒有輸出時 pattern = PAT_NONE
  uint32_t started() const { return count_; }      // 每開始一個循環就加 1

 private:
  Phrase pick(uint32_t now, const ArbiterIn& in) const;
  uint8_t topPrio(uint32_t now, const ArbiterIn& in) const;
  bool faultDue(uint32_t now) const;
  void finish(uint32_t now);

  Phrase cur_;
  uint32_t t0_ = 0, lastOn_ = 0, count_ = 0;
  uint16_t lastKey_ = 0;
  uint8_t pending_ = 0;
  Notice curNotice_ = NOTICES;
  uint8_t lastAlert_ = ALERT_NONE;
  bool fault_ = false;
  uint8_t faultPlayed_ = 0;
  uint32_t faultAt_ = 0;
  bool everOn_ = false;
  bool cut_ = false;
};

// 多顆馬達錯開啟動：每次 tick（5 ms）最多讓一顆從停變成動，關閉則立刻
class Stagger {
 public:
  uint8_t step(uint8_t want) {
    on_ &= want;
    uint8_t wait = want & (uint8_t)~on_;
    if (wait) on_ |= wait & (uint8_t)(-wait);
    return on_;
  }
 private:
  uint8_t on_ = 0;
};

constexpr uint32_t SILENCE_MS = 100;            // 換樣式前的靜默
constexpr uint32_t MIN_SHOW_MS = 500;           // 每個樣式至少呈現這麼久才認得出來
constexpr uint8_t FAULT_REPEAT = 3;             // 異常時先連播 3 次
constexpr uint32_t FAULT_REMIND_MS = 10000;     // 之後每 10 s 提醒一次，中間讓其他正常的感測器繼續警示

}  // namespace ts
