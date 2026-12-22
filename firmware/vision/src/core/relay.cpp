#include "relay.h"

namespace ts {

void Relay::onUart(uint32_t now, const uint8_t* data, size_t len) {
  now_ = now;
  parser_.feed(now, data, len, onPacketThunk, this);
}

void Relay::onPacket(const Packet& p) {
  seqLost_ += (p.type < 0x40 ? seqEnd_ : seqHop_).onSeq(now_, p.seq);
  if (p.type < 0x40) {
    io_.toPhone(p.payload - WS_FRAME_HEAD, p.len + WS_FRAME_HEAD);   // payload 前面就是 type seq len
    return;
  }
  if (p.type != T_HB_SENSOR || p.len < 1) return;
  sensorSeen_ = true;
  sensorAt_ = now_;
  sensorProto_ = p.payload[0];
  if (p.len >= 2 && sensorProto_ == PROTO_VERSION) battStage_ = p.payload[1];
}

void Relay::onPhone(const uint8_t* msg, size_t len) {
  if (len < WS_FRAME_HEAD) return;
  size_t n = get16(msg + 2);
  if (n != len - WS_FRAME_HEAD || n > MAX_PAYLOAD_TO_SENSOR) return;
  const uint8_t* p = msg + WS_FRAME_HEAD;
  if (msg[0] < 0x40) {
    uint8_t out[MAX_PAYLOAD_TO_SENSOR + 8];
    io_.toSensor(out, encodePacket(out, msg[0], msg[1], p, n));
    return;
  }
  if (msg[0] != T_CAM_CONFIG || n < 4 || p[0] > 2) return;
  camWanted_.resolution = p[0];
  camWanted_.quality = p[1] < 4 ? 4 : p[1] > 63 ? 63 : p[1];
  camWanted_.fps = p[2] < 1 ? 1 : p[2] > 30 ? 30 : p[2];
  camDirty_ = true;
}

bool Relay::takeCamConfig(CamConfig* out) {
  if (!camDirty_) return false;
  camDirty_ = false;
  *out = camWanted_;
  return true;
}

void Relay::tick(uint32_t now) {
  now_ = now;
  parser_.tick(now, onPacketThunk, this);
  if (beatSent_ && now - beatAt_ < 200) return;
  beatAt_ = beatSent_ && now - beatAt_ < 400 ? beatAt_ + 200 : now;   // 晚了一點就補回節拍，晚太多就重新開始
  beatSent_ = true;
  heartbeat(now);
}

void Relay::heartbeat(uint32_t now) {
  uint8_t p[18];
  p[0] = PROTO_VERSION;
  p[1] = (uint8_t)((state.phoneCtrl ? XF_PHONE_CTRL : 0) | (state.phoneVideo ? XF_PHONE_VIDEO : 0) |
                   (state.camOk ? XF_CAM_OK : 0) | (sensorAlive(now) ? XF_SENSOR_ALIVE : 0) |
                   (sensorProto_ != PROTO_VERSION ? XF_PROTO_MISMATCH : 0));
  p[2] = state.fps;
  p[3] = (uint8_t)state.rssi;
  put32(p + 4, now);
  put16(p + 8, parser_.crcErrors());
  put16(p + 10, seqLost_);
  p[12] = state.cam.resolution;
  p[13] = state.cam.quality;
  p[14] = state.cam.fps;
  p[15] = fw[0];
  p[16] = fw[1];
  p[17] = fw[2];
  uint8_t out[sizeof(p) + 8];
  size_t n = encodePacket(out, T_HB_XIAO, seq_++, p, sizeof(p));
  io_.toSensor(out, n);
  io_.toPhone(out + 2, n - 4);                   // 去掉 SOF 與 CRC
}

size_t wsBinaryHeader(uint8_t out[10], size_t len) {
  out[0] = 0x82;
  if (len < 126) { out[1] = (uint8_t)len; return 2; }
  int bytes = len < 65536 ? 2 : 8;
  out[1] = bytes == 2 ? 126 : 127;
  for (int i = 0; i < bytes; i++) out[2 + i] = (uint8_t)((uint64_t)len >> (8 * (bytes - 1 - i)));
  return 2 + bytes;
}

size_t jpegLength(const uint8_t* d, size_t len) {
  if (len < 4 || d[0] != 0xFF || d[1] != 0xD8) return 0;
  for (size_t i = len - 2; i >= 2; i--)
    if (d[i] == 0xFF && d[i + 1] == 0xD9) return i + 2;
  return 0;
}

}  // namespace ts
