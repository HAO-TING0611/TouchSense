// 碰硬體的部分共用的宣告
#pragma once
#include <Arduino.h>
#include <atomic>
#include <esp_camera.h>
#include <freertos/message_buffer.h>
#include "../config.h"
#include "../core/relay.h"

// ---- 各任務之間共用的狀態
struct Shared {
  std::atomic<bool> phoneCtrl{false}, phoneVideo{false}, camOk{false};
  std::atomic<uint8_t> fps{0};
  std::atomic<int8_t> rssi{0};
  std::atomic<uint32_t> camWanted{0}, camNow{0};   // CamConfig 打包成一個數字，見 packCam
  std::atomic<uint32_t> framesSent{0}, framesBad{0}, framesSkipped{0}, jpegBytes{0}, ctrlDropped{0};
  std::atomic<bool> saving{false}, videoStopped{false};   // 低電量：關相機與 Wi-Fi
  std::atomic<bool> usbVideo{false};               // 影像改從 USB 送出，Wi-Fi 不通時也看得到相機
};
extern Shared shared;

inline uint32_t packCam(const ts::CamConfig& c) { return c.resolution | c.quality << 8 | c.fps << 16; }
inline ts::CamConfig unpackCam(uint32_t v) {
  ts::CamConfig c;
  c.resolution = (uint8_t)v;
  c.quality = (uint8_t)(v >> 8);
  c.fps = (uint8_t)(v >> 16);
  return c;
}

// 兩個方向各一條佇列；每條都只有一個任務寫、一個任務讀
extern MessageBufferHandle_t toPhoneQueue, toSensorQueue;

// ---- camera.cpp
bool cameraBegin();
void cameraEnd();
void cameraApply(const ts::CamConfig& c);

// ---- net.cpp
void netBegin();                                   // 依存檔開熱點或連 Wi-Fi，並啟動兩個 WebSocket 任務
void netCommand(const String& cmd, const String& arg);
String netStatus();
void netTest();                                    // 印出 Wi-Fi 的檢查結果，格式見 vision.ino 的 selfTest

void outf(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
