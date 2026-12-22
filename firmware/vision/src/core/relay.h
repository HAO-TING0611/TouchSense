// XIAO 的全部轉送規則：UART 封包與 WebSocket 81 訊息互轉、心跳、相機設定檢查（PROTOCOL.md 第 5、6、8 節）。
// 不含任何 Arduino 函式，所以 test/ 可以在電腦上直接跑。所有函式都要在同一個任務裡呼叫。
#pragma once
#include "packet.h"

namespace ts {

constexpr uint8_t T_CAM_CONFIG = 0x42;
constexpr size_t WS_FRAME_HEAD = 4;              // type seq len
constexpr size_t WS_VIDEO_HEAD = 6;              // frame_id capture_ms

struct CamConfig {
  uint8_t resolution = 1, quality = 12, fps = 10;   // 0 QVGA、1 VGA、2 SVGA
};

struct RelayIo {
  virtual void toSensor(const uint8_t* data, size_t len) = 0;   // 完整的 UART 封包
  virtual void toPhone(const uint8_t* data, size_t len) = 0;    // 一則 WebSocket 81 訊息
};

class Relay {
 public:
  Relay(RelayIo& io, const uint8_t (&fwVersion)[3]) : fw(fwVersion), io_(io) {}
  const uint8_t (&fw)[3];

  // 由呼叫端更新，放進下一則心跳
  struct {
    bool phoneCtrl = false, phoneVideo = false, camOk = false;
    uint8_t fps = 0;
    int8_t rssi = 0;
    CamConfig cam;
  } state;

  void onUart(uint32_t now, const uint8_t* data, size_t len);
  void onPhone(const uint8_t* msg, size_t len);
  void tick(uint32_t now);

  bool takeCamConfig(CamConfig* out);            // 手機要求改相機設定時回傳 true 一次
  bool sensorAlive(uint32_t now) const { return sensorSeen_ && now - sensorAt_ <= 2000; }
  uint8_t battStage() const { return battStage_; }
  uint16_t crcErrors() const { return parser_.crcErrors(); }
  uint16_t seqLost() const { return seqLost_; }

 private:
  static void onPacketThunk(void* self, const Packet& p) { static_cast<Relay*>(self)->onPacket(p); }
  void onPacket(const Packet& p);
  void heartbeat(uint32_t now);

  RelayIo& io_;
  uint8_t rx_[MAX_PAYLOAD + 8];
  PacketParser parser_{rx_, MAX_PAYLOAD};
  SeqCounter seqEnd_, seqHop_;                   // 感測端的端對端與鄰居兩個計數器
  uint16_t seqLost_ = 0;
  uint32_t now_ = 0, sensorAt_ = 0, beatAt_ = 0;
  bool sensorSeen_ = false, beatSent_ = false;
  uint8_t sensorProto_ = PROTO_VERSION, battStage_ = BATT_NORMAL, seq_ = 0;
  CamConfig camWanted_;
  bool camDirty_ = false;
};

// WebSocket 二進位訊息的外框（伺服器送出，不加遮罩），回傳外框長度
size_t wsBinaryHeader(uint8_t out[10], size_t len);

// 一幀 JPEG 的實際長度：從 FF D8 到最後一個 FF D9。不完整時回傳 0
size_t jpegLength(const uint8_t* data, size_t len);

}  // namespace ts
