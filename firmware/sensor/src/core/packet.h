// UART 封包編解碼（PROTOCOL.md 第 5、6.2 節）
#ifndef TS_PACKET_H
#define TS_PACKET_H
#include "protocol.h"

namespace ts {

uint16_t crc16(const uint8_t* data, size_t len);

// 寫出 AA 55 type seq len payload crc，回傳總長度（len + 8）。out 至少要 len + 8 bytes。
size_t encodePacket(uint8_t* out, uint8_t type, uint8_t seq, const uint8_t* payload, size_t len);

struct Packet {
  uint8_t type, seq;
  uint16_t len;
  const uint8_t* payload;   // 只在回呼期間有效
};

// 接收與重新同步（第 5.7 節）。buf 由使用者提供，至少要 maxPayload + 8 bytes
class PacketParser {
 public:
  PacketParser(uint8_t* buf, size_t maxPayload) : buf_(buf), maxPayload_(maxPayload) {}
  typedef void (*Handler)(void* ctx, const Packet& p);
  void feed(uint32_t now, const uint8_t* data, size_t n, Handler h, void* ctx);
  void tick(uint32_t now, Handler h, void* ctx);   // 處理 20 ms 沒有新位元組的假 SOF
  void reset() { n_ = 0; }
  uint16_t crcErrors() const { return crcErrors_; }

 private:
  void drain(Handler h, void* ctx, bool idle);
  void drop(size_t k);
  uint8_t* const buf_;
  const size_t maxPayload_;
  size_t n_ = 0;
  uint32_t lastByte_ = 0;
  uint16_t crcErrors_ = 0;
};

// 依 seq 統計掉包（第 6.2 節）
class SeqCounter {
 public:
  uint16_t onSeq(uint32_t now, uint8_t seq);   // 回傳這次發現掉了幾個
 private:
  bool seen_ = false;
  uint8_t last_ = 0;
  uint32_t at_ = 0;
};

}  // namespace ts
#endif
