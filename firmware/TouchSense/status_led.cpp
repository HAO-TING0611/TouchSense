#include "status_led.h"
#include "config.h"

enum LedColor : uint8_t { LED_BLUE, LED_GREEN };

static void ledSet(bool on, LedColor color) {
#if STATUS_LED_RGB
  const uint8_t b = STATUS_LED_BRIGHTNESS;
  if (!on) rgbLedWrite(STATUS_LED_PIN, 0, 0, 0);
  else if (color == LED_GREEN) rgbLedWrite(STATUS_LED_PIN, 0, b, 0);
  else rgbLedWrite(STATUS_LED_PIN, 0, 0, b);
#else
  (void)color;   // single color: the blink speed tells the states apart instead
  digitalWrite(STATUS_LED_PIN, (on != (STATUS_LED_ACTIVE_LOW != 0)) ? HIGH : LOW);
#endif
}

void statusLedBegin() {
#if !STATUS_LED_RGB
  pinMode(STATUS_LED_PIN, OUTPUT);
#endif
  ledSet(false, LED_BLUE);
}

void statusLedUpdate(bool bleConnected, bool wifiConnected) {
  static bool lit = false;
  static bool lastSolid = false;
  static LedColor lastColor = LED_BLUE;
  static uint32_t lastToggle = 0;

  const LedColor color = bleConnected ? LED_GREEN : LED_BLUE;
  const bool solid = bleConnected && wifiConnected;
  const bool modeChanged = solid != lastSolid || color != lastColor;
#if STATUS_LED_RGB
  const uint32_t blinkMs = STATUS_LED_BLINK_MS;
#else
  const uint32_t blinkMs = bleConnected ? STATUS_LED_BLINK_MS : STATUS_LED_FAST_BLINK_MS;
#endif

  bool on;
  if (solid) {
    on = true;
  } else if (modeChanged) {
    on = true;                      // start a new blink pattern lit, right away
    lastToggle = millis();
  } else if (millis() - lastToggle >= blinkMs) {
    on = !lit;
    lastToggle = millis();
  } else {
    on = lit;
  }

  if (!modeChanged && on == lit) return;   // only touch the LED when something changes
  lit = on;
  lastSolid = solid;
  lastColor = color;
  ledSet(on, color);
}
