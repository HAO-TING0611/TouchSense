/*
 * TouchSense — ESP32-S3 thermal haptics wearable
 *
 * An MLX90640 thermal camera (32x24) looks ahead; when something in the left or
 * right half of the view is hotter than the trigger temperature, that side's
 * vibration motor buzzes (stronger = closer). The phone app connects over BLE
 * for status, alerts and settings; large data (frames, alert snapshots) will go
 * over Wi-Fi via the phone's hotspot.
 *
 * Board:     ESP32-S3 (Arduino-ESP32 core 3.x, BLE library uses NimBLE)
 * Libraries: Adafruit MLX90640 (+ Adafruit BusIO)
 * Protocol:  docs/protocol.md
 * Settings:  config.h
 */

#include "config.h"
#include "settings.h"
#include "battery.h"
#include "haptics.h"
#include "alerts.h"
#include "thermal.h"
#include "wifi_link.h"
#include "ble_service.h"
#include "status_led.h"

void setup() {
  Serial.begin(115200);
  delay(500);
  setCpuFrequencyMhz(240);
  Serial.println("\nTouch Sensor " FW_VERSION);
  statusLedBegin();

  settingsBegin();
  batteryBegin();
  motorsBegin();
  motorsStartSelfTest();   // left buzz, then right — check wiring and sides

  alertsBegin();
  thermalBegin();          // keeps going without a camera so BLE can still be tested
  wifiBegin();
  bleBegin();
}

void loop() {
  bleLoop();
  wifiLoop();
  statusLedUpdate(bleConnected(), wifiState() == WIFI_CONNECTED);   // see status_led.h
  delay(10);
}
