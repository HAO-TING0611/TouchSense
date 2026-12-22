/*
 * 觸見 TouchSense：感測頭 XIAO ESP32S3 Sense 影像端韌體
 *
 * 開 Wi-Fi 熱點，把相機影像送給手機（WebSocket 82），並在手機（WebSocket 81）與 DevKit（UART）之間轉送封包。
 * 不辨識、不判斷。協定見 protocol/PROTOCOL.md。在序列埠監看視窗（115200）輸入 help 看指令。
 *
 *   src/core  轉送規則，不含 Arduino 函式，用 test\run.cmd 在電腦上測試
 *   src/hal   相機、Wi-Fi、WebSocket
 *   src/config.h  腳位、熱點預設值、相機方向
 *
 * 用 USB 供電或燒錄前，先拔掉 JP2（8 芯線第 2 芯的 3V3）。
 */
#include <esp_task_wdt.h>
#include <stdarg.h>
#include "src/hal/hal.h"

Shared shared;
MessageBufferHandle_t toPhoneQueue, toSensorQueue;
static std::atomic<bool> sensorAlive{false};
static std::atomic<uint16_t> crcErrors{0}, seqLost{0};

void outf(const char* fmt, ...) {
  char b[256];
  va_list a;
  va_start(a, fmt);
  vsnprintf(b, sizeof(b), fmt, a);
  va_end(a);
  Serial.println(b);
}

struct Io : ts::RelayIo {
  void toSensor(const uint8_t* d, size_t n) override {
    if ((size_t)Serial1.availableForWrite() >= n) Serial1.write(d, n);
  }
  void toPhone(const uint8_t* d, size_t n) override {
    if (shared.phoneCtrl && xMessageBufferSend(toPhoneQueue, d, n, 0) == 0) shared.ctrlDropped++;
  }
};

// 收發 UART、心跳。優先權最高，不碰 Wi-Fi，所以網路再慢也不會讓 DevKit 以為 XIAO 當機
static void linkTask(void*) {
  static Io io;
  static ts::Relay relay(io, XIAO_FW);
  static uint8_t buf[512];
  uint32_t lowAt = 0, normalAt = 0;
  esp_task_wdt_add(nullptr);
  for (;;) {
    uint32_t now = millis();
    for (int n; (n = Serial1.available()) > 0;) {
      n = Serial1.read(buf, min<int>(n, sizeof(buf)));
      if (n <= 0) break;
      relay.onUart(now, buf, n);
    }
    for (size_t n; (n = xMessageBufferReceive(toSensorQueue, buf, sizeof(buf), 0)) > 0;) relay.onPhone(buf, n);

    ts::CamConfig c;
    if (relay.takeCamConfig(&c)) shared.camWanted = packCam(c);
    relay.state.phoneCtrl = shared.phoneCtrl;
    relay.state.phoneVideo = shared.phoneVideo;
    relay.state.camOk = shared.camOk;
    relay.state.fps = shared.fps;
    relay.state.rssi = shared.rssi;
    if (uint32_t v = shared.camNow) relay.state.cam = unpackCam(v);
    relay.tick(now);

    sensorAlive = relay.sensorAlive(now);
    crcErrors = relay.crcErrors();
    seqLost = relay.seqLost();

    // 麵包板版的 DevKit 不能切斷 XIAO 電源，所以低電量時由 XIAO 自己關相機與 Wi-Fi；恢復後重新開機
    bool low = sensorAlive && relay.battStage() >= ts::BATT_STAGE1;
    bool normal = sensorAlive && relay.battStage() == ts::BATT_NORMAL;
    if (!low) lowAt = now;
    if (!normal) normalAt = now;
    if (now - lowAt > 2000) shared.saving = true;
    if (shared.videoStopped && now - normalAt > 5000) ESP.restart();

    esp_task_wdt_reset();
    delay(1);
  }
}

// 逐項檢查。格式和 DevKit 的測試指令相同（@R 項目 PASS|FAIL|INFO 說明），測試面板.html 可以直接看。
// 從手機測的時候，DevKit 會用心跳裡的旗標回報相機與連線，不經過這裡。
static void selfTest() {
  for (uint32_t t0 = millis(); !shared.camOk && millis() - t0 < 4000;) delay(50);   // 剛開機時相機還在啟動，先等一下，免得誤報
  if (shared.camOk) outf("@R cam PASS 相機正常，最近一張 %lu kB，壞的 %lu 張", (unsigned long)(shared.jpegBytes / 1024), (unsigned long)shared.framesBad);
  else outf("@R cam FAIL 相機沒有影像：檢查相機排線與擴充板是否壓緊");
  netTest();
  if (sensorAlive) outf("@R uart PASS DevKit 有回應，CRC 錯誤 %u，掉包 %u", (unsigned)crcErrors, (unsigned)seqLost);
  else outf("@R uart FAIL DevKit 沒有回應：檢查它的電源、TX 與 RX 有沒有接反");
  outf("@DONE");
}

static void command(String line) {
  line.trim();
  int sp = line.indexOf(' ');
  String cmd = sp < 0 ? line : line.substring(0, sp), arg = sp < 0 ? "" : line.substring(sp + 1);
  if (!cmd.length()) return;
  if (cmd == "all") selfTest();
  else if (cmd == "stream") {
    shared.usbVideo = arg == "on";
    outf("# USB 影像：%s", shared.usbVideo ? "開" : "關");
  } else if (cmd == "status" || cmd == "info") {
    ts::CamConfig c = unpackCam(shared.camNow);
    outf("# %s", netStatus().c_str());
    outf("# 手機：控制%s，影像%s，訊號 %d dBm", shared.phoneCtrl ? "已連" : "未連", shared.phoneVideo ? "已連" : "未連", (int)shared.rssi);
    outf("# 相機：%s，解析度 %u，品質 %u，目標 %u fps，實際送出 %u fps，上一幀 %lu kB；送出 %lu、塞車丟掉 %lu、壞的 %lu",
         shared.camOk ? "正常" : "沒有影像", c.resolution, c.quality, c.fps, (unsigned)shared.fps,
         (unsigned long)(shared.jpegBytes / 1024), (unsigned long)shared.framesSent, (unsigned long)shared.framesSkipped,
         (unsigned long)shared.framesBad);
    outf("# DevKit：%s，CRC 錯誤 %u，掉包 %u；控制訊息丟掉 %lu", sensorAlive ? "有回應" : "沒有回應", (unsigned)crcErrors,
         (unsigned)seqLost, (unsigned long)shared.ctrlDropped);
    outf("# 開機 %lu 秒，剩餘記憶體 %lu kB", (unsigned long)(millis() / 1000), (unsigned long)(ESP.getFreeHeap() / 1024));
  } else if (cmd == "ssid" || cmd == "pw" || cmd == "appw" || cmd == "mode") netCommand(cmd, arg);
  else outf("# 指令：status｜all 逐項檢查｜stream on/off 影像從 USB 送出｜ssid 名稱｜pw 密碼｜mode sta（連現有 Wi-Fi）｜mode ap（自己開熱點）｜appw 熱點密碼");
}

void setup() {
  pinMode(LED_PIN, OUTPUT);
  digitalWrite(LED_PIN, HIGH);
  Serial.setTxBufferSize(2048);
  Serial.begin(115200);
  Serial.setTxTimeoutMs(20);                       // 電腦沒在讀的時候不要卡住
  shared.camWanted = packCam(ts::CamConfig());
  toPhoneQueue = xMessageBufferCreate(8192);
  toSensorQueue = xMessageBufferCreate(1024);
  Serial1.setRxBufferSize(4096);                   // 熱像封包 1544 bytes
  Serial1.setTxBufferSize(1024);
  Serial1.begin(LINK_BAUD, SERIAL_8N1, LINK_RX_PIN, LINK_TX_PIN);
  xTaskCreatePinnedToCore(linkTask, "link", 8192, nullptr, 6, nullptr, 1);   // 先開始：2 秒內要送出第一則心跳
  netBegin();
}

void loop() {
  static String line;
  while (Serial.available()) {
    char ch = Serial.read();
    if (ch == '\n' || ch == '\r') { command(line); line = ""; }
    else if (line.length() < 100) line += ch;
  }
  bool on = shared.phoneCtrl || (!shared.saving && millis() / 500 % 2);      // 恆亮：手機已連；閃：等連線
  digitalWrite(LED_PIN, on ? LOW : HIGH);
  delay(10);
}
