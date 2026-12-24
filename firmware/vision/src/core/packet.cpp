#include "packet.h"

namespace ts {

// 每個位元組的 CRC 先在編譯時算好，執行時查表：熱像封包 1.5 KB，逐位元算會在鎖裡拖住控制迴圈
struct CrcTable {
  uint16_t v[256];
  constexpr CrcTable() : v() {
    for (int i = 0; i < 256; i++) {
      uint16_t c = (uint16_t)(i << 8);
      for (int b = 0; b < 8; b++) c = (uint16_t)((c & 0x8000) ? (c << 1) ^ 0x1021 : c << 1);
      v[i] = c;
    }
  }
};
static constexpr CrcTable CRC_TABLE;

uint16_t crc16(const uint8_t* data, size_t len) {
  uint16_t crc = 0xFFFF;
  for (size_t i = 0; i < len; i++) crc = (uint16_t)(crc << 8 ^ CRC_TABLE.v[(crc >> 8) ^ data[i]]);
  return crc;
}

size_t encodePacket(uint8_t* out, uint8_t type, uint8_t seq, const uint8_t* payload, size_t len) {
  out[0] = 0xAA;
  out[1] = 0x55;
  out[2] = type;
  out[3] = seq;
  put16(out + 4, (uint16_t)len);
  if (len) memcpy(out + 6, payload, len);
  put16(out + 6 + len, crc16(out + 2, len + 4));
  return len + 8;
}

void PacketParser::drop(size_t k) {
  n_ -= k;
  memmove(buf_, buf_ + k, n_);
}

void PacketParser::feed(uint32_t now, const uint8_t* data, size_t n, Handler h, void* ctx) {
  for (size_t i = 0; i < n; i++) {
    buf_[n_++] = data[i];
    drain(h, ctx, false);   // 緩衝區放得下最大封包，drain 之後一定還有空位
  }
  if (n) lastByte_ = now;
}

void PacketParser::tick(uint32_t now, Handler h, void* ctx) {
  if (n_ && now - lastByte_ > 20) {
    drain(h, ctx, true);
    lastByte_ = now;
  }
}

void PacketParser::drain(Handler h, void* ctx, bool idle) {
  for (;;) {
    size_t i = 0;
    while (i < n_ && !(buf_[i] == 0xAA && (i + 1 == n_ || buf_[i + 1] == 0x55))) i++;
    if (i) drop(i);
    if (n_ < 6) {
      if (!idle || n_ == 0) return;
      drop(1);
      continue;
    }
    size_t len = get16(buf_ + 4);
    if (len > maxPayload_) { drop(1); continue; }
    if (n_ < len + 8) {
      if (!idle) return;
      drop(1);              // 等不到後面的內容：假 SOF，只丟 1 byte
      continue;
    }
    if (crc16(buf_ + 2, len + 4) != get16(buf_ + 6 + len)) {
      crcErrors_++;
      drop(1);
      continue;
    }
    Packet p = {buf_[2], buf_[3], (uint16_t)len, buf_ + 6};
    h(ctx, p);
    drop(len + 8);
  }
}

uint16_t SeqCounter::onSeq(uint32_t now, uint8_t seq) {
  uint8_t d = (uint8_t)(seq - last_);
  bool count = seen_ && now - at_ <= 1000 && d >= 2 && d <= 127;
  seen_ = true;
  last_ = seq;
  at_ = now;
  return count ? (uint16_t)(d - 1) : 0;
}

}  // namespace ts
