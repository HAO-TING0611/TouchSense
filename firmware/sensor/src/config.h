// 腳位與安裝方向（來源：麵包板版_硬體佈局規劃.md 第 4 節；主板 PCB 的腳位相同，另外多接三支，見下面）。接線改了只改這裡。
#pragma once
#include <stdint.h>

constexpr uint8_t MOTOR_PIN[6] = {4, 5, 6, 7, 15, 16};   // 接頭 ERM1–ERM6。有馬達的是 2（後）、4（左）、5（前）、6（右）
constexpr uint8_t BUZZER_PIN = 14;
constexpr uint8_t SDA0_PIN = 8, SCL0_PIN = 9;            // MLX90640 0x33、VL53L5CX 0x29
constexpr uint8_t SDA1_PIN = 41, SCL1_PIN = 42;          // MAX17048 0x36、OLED 0x3C
constexpr uint8_t XIAO_RX_PIN = 18, XIAO_TX_PIN = 17;    // 由 DevKit 這端看
constexpr uint8_t CHG_PIN = 39, PGOOD_PIN = 38;          // 低電位 = 成立（選用線）
constexpr uint8_t LED_PIN = 48;                          // DevKitC-1 v1.0；v1.1 是 38，會和 PGOOD 衝突
// 只有 PCB 版和輕量版有接，麵包板版這三支腳空著，所以三種手套用同一份韌體
constexpr uint8_t XIAO_EN_PIN = 40;                      // 高電位 = 給相機板供電。主板上有下拉，不拉高它就沒電
constexpr uint8_t GREEN_PIN = 21, RED_PIN = 47;          // 主板的 D8 綠、D9 紅，高電位亮

constexpr uint32_t I2C0_HZ = 1000000;                    // 熱像 16 Hz 子頁要 1 MHz 才讀得完
constexpr uint32_t EEPROM_HZ = 400000;                   // 熱像的校正資料（EEPROM）最快只能用 400 kHz 讀（MLX90640 規格書）
constexpr uint32_t XIAO_BAUD = 460800;
constexpr uint32_t MOTOR_PWM_HZ = 20000;

// 感測器原始順序 → 畫面座標（左上為 0）。左右以「戴右手、手背朝上」為準。
// 熱像模組橫著鎖在前殼時，感測元件的 32 格長邊其實是上下方向（2026-12-23 手勢實錄確認），韌體轉 90° 成正的。
// 32×24 放不下轉過的 24×32：上下各裁 4 格，左右各補 4 欄無效。模組改直放時設成 false，改用下面兩個翻轉。
constexpr bool THERMAL_TURNED = true;
constexpr bool THERMAL_FLIP_X = true, THERMAL_FLIP_Y = false;
constexpr bool TOF_FLIP_X = false, TOF_FLIP_Y = true, TOF_SWAP_XY = true;   // 2026-12-23 用手勢實錄確認：模組裝上後是轉 90° 的
// 暫時處理（2026-12-23）：ToF 沒貼平前殼，畫面下半部一直讀到窗口邊緣（約 1–6 cm）。機構修好後改回 false，代價見 dropWindowGlare
constexpr bool TOF_GLARE_FIX = true;
