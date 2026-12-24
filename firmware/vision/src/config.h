// XIAO ESP32S3 Sense 的腳位與預設值。改接線或改預設值只改這裡。
#pragma once
#include <stdint.h>

constexpr uint8_t XIAO_FW[3] = {0, 2, 0};

constexpr uint8_t LINK_RX_PIN = 44, LINK_TX_PIN = 43;   // D7、D6 → 8 芯線第 8、7 芯，接到 DevKit
constexpr uint32_t LINK_BAUD = 460800;
constexpr uint8_t LED_PIN = 21;                         // 板載黃燈，低電位亮

// 熱點名稱是 TouchSense-XXXX（XXXX = MAC 最後兩個位元組）。這個預設密碼是公開的，
// 第一次使用就要用序列埠指令 appw 改掉，會存起來。
constexpr char AP_PASS_DEFAULT[] = "touchsense";
constexpr uint8_t AP_CHANNEL = 6;

// 相機裝上頭板後，影像要轉成「從手背往前看」的方向（PROTOCOL.md 第 7.9 節）。2026-12-23 用實拍的文字確認要上下翻。
constexpr bool CAM_VFLIP = true, CAM_HMIRROR = false;
