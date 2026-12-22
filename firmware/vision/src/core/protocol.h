// 觸見通訊協定第 1 版的常數（protocol/PROTOCOL.md）。數值改動時兩邊要一起改。
#ifndef TS_PROTOCOL_H
#define TS_PROTOCOL_H
#include <stddef.h>
#include <stdint.h>
#include <string.h>

namespace ts {

constexpr uint8_t PROTO_VERSION = 1;
constexpr uint8_t FW_MAJOR = 0, FW_MINOR = 2, FW_PATCH = 0;
constexpr size_t MAX_PAYLOAD = 1536;           // 感測端送出
constexpr size_t MAX_PAYLOAD_TO_SENSOR = 64;   // 感測端收到

// 訊息種類（第 8 節）
enum MsgType : uint8_t {
  T_STATUS = 0x01, T_TOF_FRAME = 0x02, T_THERMAL_FRAME = 0x03, T_EVENT = 0x05, T_PARAM_VALUE = 0x06, T_LOG = 0x07,
  T_TEST_RESULT = 0x08,
  T_VISION_RESULT = 0x20, T_PARAM_SET = 0x21, T_PARAM_GET = 0x22, T_MODE_SET = 0x23, T_HAPTIC_TEST = 0x24,
  T_STREAM_CTRL = 0x25, T_TEST_RUN = 0x26, T_HB_SENSOR = 0x40, T_HB_XIAO = 0x41,
};

enum Lifecycle : uint8_t { LC_INIT, LC_CALIBRATING, LC_READY, LC_RUNNING, LC_LOW_BATTERY, LC_ERROR, LC_TEST };

// 第 7.2 節：三個獨立開關的位元遮罩（2026-12-20 起取代「導航／溫度」二選一）
enum Feature : uint8_t { FEAT_SHARP = 0x01, FEAT_THERMAL = 0x02, FEAT_GRASP = 0x04, FEAT_ALL = 0x07 };

enum Conn : uint8_t { CONN_STANDALONE, CONN_CONNECTED };
enum BattStage : uint8_t { BATT_NORMAL, BATT_STAGE1, BATT_STAGE2, BATT_STAGE3, BATT_SHUTDOWN };
enum PowerFlag : uint8_t { PWR_CHARGING = 0x01, PWR_USB_PRESENT = 0x02, PWR_XIAO_POWERED = 0x04 };

enum ErrorFlag : uint32_t {
  ERR_TOF = 1u << 0, ERR_THERMAL = 1u << 1, ERR_IMU = 1u << 2, ERR_FUEL_GAUGE = 1u << 3, ERR_OLED = 1u << 4,
  ERR_XIAO_LINK = 1u << 5, ERR_XIAO_RESET_FAILED = 1u << 6, ERR_VISION_STALE = 1u << 7, ERR_CAMERA = 1u << 8,
  ERR_PROTO_MISMATCH = 1u << 9, ERR_NVS = 1u << 10, ERR_CALIB_TIMEOUT = 1u << 11,
};

enum StreamFlag : uint8_t { STREAM_TOF = 0x01, STREAM_THERMAL = 0x02, STREAM_IMU = 0x04, STREAM_LOG = 0x08 };
enum HazardClass : uint8_t { HAZ_NONE, HAZ_BLADE, HAZ_POINT, HAZ_SHARD, HAZ_SCISSORS };
enum AlertKind : uint8_t { ALERT_NONE, ALERT_SHARP, ALERT_HOT_WARN, ALERT_HOT_STRONG, ALERT_COLD, ALERT_DISTANCE, ALERT_KINDS };

enum EventId : uint8_t {
  EVT_ALERT_ON = 1, EVT_ALERT_OFF, EVT_MODE_CHANGED, EVT_GESTURE, EVT_DEGRADED, EVT_RECOVERED, EVT_LIFECYCLE_CHANGED,
  EVT_XIAO_RESET, EVT_UNKNOWN_OBJECT, EVT_HAPTIC_TEST,
};
enum DegradeKind : uint8_t { DEG_LINK = 1, DEG_BATTERY, DEG_SENSOR, DEG_VISION_STALE };
enum ModeSource : uint8_t { SRC_GESTURE, SRC_ELECTRODE, SRC_PHONE };

enum PatternId : uint8_t {
  PAT_NONE = 0x00, PAT_NAV = 0x01, PAT_TEMP = 0x02, PAT_MODE_CONFIRM = 0x10, PAT_LINK_DEGRADED = 0x11,
  PAT_UNKNOWN_OBJECT = 0x12, PAT_BATT_STAGE = 0x13, PAT_SHUTDOWN_IMMINENT = 0x14, PAT_DANGER = 0x20,
  PAT_ALERT_CLEARED = 0x21, PAT_SYSTEM_FAULT = 0x30,
  PAT_TEST_CONST = 0x80, PAT_TEST_DOUBLE = 0x81, PAT_TEST_PULSE = 0x82, PAT_TEST_ACCEL = 0x83,
};
constexpr uint8_t PRIO_NONE = 0xFF;

// 第 7.16 節：硬體測試的項目與結果
enum TestItem : uint8_t {
  TI_STOP = 0x00, TI_ALL, TI_I2C0, TI_I2C1, TI_THERMAL, TI_TOF, TI_BATTERY, TI_OLED, TI_XIAO, TI_CAMERA,
  TI_MOTOR = 0x10, TI_MOTOR_SEQ, TI_MOTOR_RAMP, TI_BUZZER, TI_LED,
  TI_WIRES = 0x20,
};
enum TestVerdict : uint8_t { TV_RUNNING, TV_PASS, TV_FAIL, TV_CHECK, TV_STOPPED, TV_REJECTED };

enum ParamResult : uint8_t { RES_OK, RES_CLAMPED, RES_UNKNOWN_ID, RES_READ_ONLY, RES_REJECTED };
enum XiaoFlag : uint8_t { XF_PHONE_CTRL = 0x01, XF_PHONE_VIDEO = 0x02, XF_CAM_OK = 0x04, XF_SENSOR_ALIVE = 0x08, XF_PROTO_MISMATCH = 0x10 };

constexpr int16_t TEMP_INVALID = -32768;

// 小端序讀寫：逐位元組組合，不把緩衝區轉型成結構
inline void put16(uint8_t* p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
inline void put32(uint8_t* p, uint32_t v) { put16(p, (uint16_t)v); put16(p + 2, (uint16_t)(v >> 16)); }
inline uint16_t get16(const uint8_t* p) { return (uint16_t)(p[0] | (p[1] << 8)); }
inline uint32_t get32(const uint8_t* p) { return (uint32_t)get16(p) | ((uint32_t)get16(p + 2) << 16); }

}  // namespace ts
#endif
