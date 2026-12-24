// 碰硬體的部分共用的東西
#pragma once
#include <Arduino.h>
#include <Wire.h>
#include "../config.h"
#include <mutex>
#include "../core/glove.h"

extern ts::Glove glove;
extern std::mutex gloveMutex;
struct GloveGuard { std::lock_guard<std::mutex> hold{gloveMutex}; };   // 每次存取 glove 都要先上鎖

// ---- 文字輸出（兩個 USB 孔同時送）
void outLine(const char* s);
void outf(const char* fmt, ...) __attribute__((format(printf, 1, 2)));

// ---- 感測器（sensors.cpp）
struct SensorStats { volatile uint32_t frames, errors, inits; volatile uint32_t worstMs; };
extern SensorStats tofStats, thermalStats;
extern volatile uint8_t tofValid;                // 最新一幀有目標的區塊數
extern volatile uint16_t thermalBad;             // 最新一幀的異常像素數
extern volatile float thermalAvg;                // 最新一幀的平均溫度，°C
extern volatile bool streamTof, streamThermal;   // 在序列埠送出原始畫面（格式同 bb_test，測試面板可以直接看）
enum LineState : uint8_t { LINE_LOW, LINE_PULLED_UP, LINE_STUCK_HIGH, LINE_OPEN };
extern LineState lineSda, lineScl;               // 最近一次量到的 I2C0 線路狀態（開機時、線路監看結束時）
void sensorsBegin();
bool ping(TwoWire& w, uint8_t addr);
LineState checkLine(uint8_t pin, uint32_t settleUs = 2000);   // 要在匯流排停用時呼叫。settleUs：換上拉或下拉後等多久才讀
extern const char* const LINE_TEXT[];            // LineState 的說明
int scanHead(uint8_t* found, int max);           // 掃描 I2C0，回傳找到幾個位址；可以和感測器任務同時執行
bool sensorsPark(uint32_t timeoutMs);            // 讓兩個感測器任務停在安全的地方並放開 I2C0。逾時回傳 false（已自動恢復）
bool sensorsResume();                             // 重新檢查線路後恢復（或第一次啟動）。有線碰到 3V3 時不恢復，回傳 false

// ---- 馬達、蜂鳴器、電量、OLED、LED、設定保存（board.cpp）
void motorsBegin();
void motorsWrite(const ts::Output& o);
void settingsLoad();
void houseBegin();
void houseTick(uint32_t now);                    // 在 loop() 呼叫：電量、OLED、LED、寫入設定
void i2c1Begin();
void batteryTick();                              // 立刻讀一次電量計，結果放進 glove
bool gaugeRead(uint8_t reg, uint16_t* out);      // 讀電量計（0x36）的一個 16 位元暫存器
void oledSplash();                               // 開機畫面（Logo）停留約 2 秒，之後 houseTick() 換成狀態畫面
extern bool oledSeen;                            // 這隻手套的螢幕曾經有回應（存在 NVS）。輕量版沒有螢幕，不能說它壞了
bool oledTest();                                 // 顯示測試畫面 5 秒。沒有回應時回傳 false
void ledHold(uint32_t rgb, uint32_t ms);         // 暫時改用指定的顏色，0 ms = 恢復

// ---- 硬體測試（selftest.cpp）：手機與序列埠共用
void selftestTick(uint32_t now);                 // 在 loop() 呼叫：每次最多做一項

// ---- 序列埠指令（console.cpp）
enum SimMode : uint8_t { SIM_OFF, SIM_CLEAR, SIM_SHARP };
extern volatile SimMode simMode;
void simTick(uint32_t now);                      // 沒有 XIAO 和手機時，自己假裝收到它們的封包
void consoleTick();
void announceTick();                             // 樣式或狀態改變時印一行

extern volatile uint32_t txDropped, worstTickUs;
