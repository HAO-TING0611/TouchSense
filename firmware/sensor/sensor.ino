/*
 * 觸見 TouchSense：手背 DevKitC-1（ESP32-S3 N16R8）感測端韌體
 *
 * 讀 ToF 與熱像，決定要不要警示，控制 4 顆震動模組。不開 Wi-Fi 與藍牙；對外只有接到 XIAO 的 UART。
 * 沒有手機或 XIAO 時照常運作（獨立模式）。在序列埠監看視窗（115200）輸入 help 看指令。
 *
 *   src/core  判斷邏輯，不含 Arduino 函式，用 test\run.cmd 在電腦上測試
 *   src/hal   碰硬體的部分
 *   src/config.h  腳位與安裝方向
 */
#include <esp_task_wdt.h>
#include "src/hal/board.h"

volatile uint32_t txDropped = 0, worstTickUs = 0;

// 送往 XIAO。只放進緩衝區，不等待；放不下就丟掉（協定不重傳）
static void sendToXiao(void*, const uint8_t* data, size_t len) {
  size_t reserve = len > 200 ? 512 : 0;        // 大的熱像畫面要留空間給心跳與事件
  if ((size_t)Serial1.availableForWrite() < len + reserve) { txDropped = txDropped + 1; return; }
  Serial1.write(data, len);
}

ts::Glove glove(sendToXiao, nullptr);

std::mutex gloveMutex;

// 每 5 ms：收封包、判斷、輸出震動。卡住 5 秒會被看門狗重新開機，馬達不會一直開著
static void controlTask(void*) {
  esp_task_wdt_add(nullptr);
  TickType_t next = xTaskGetTickCount();
  uint8_t buf[256];
  for (;;) {
    uint32_t t0 = micros();
    ts::Output out;
    {
      GloveGuard g;
      const uint32_t now = millis();             // 上鎖之後才讀：感測器任務可能剛寫入更新的時間，早讀會變成「資料來自未來」
      int n = Serial1.available();
      if (n > 0) {
        n = Serial1.read(buf, n > (int)sizeof(buf) ? sizeof(buf) : n);
        if (simMode == SIM_OFF && n > 0) glove.onUart(now, buf, n);
      }
      simTick(now);
      out = glove.tick(now);
    }
    motorsWrite(out);
    esp_task_wdt_reset();
    uint32_t us = micros() - t0;
    if (us > worstTickUs) worstTickUs = us;
    vTaskDelayUntil(&next, pdMS_TO_TICKS(5));
  }
}

void setup() {
  motorsBegin();                               // 最先做：開機過程馬達與蜂鳴器不會亂動
  Serial.setTxBufferSize(4096);
  Serial.begin(115200);
  Serial.setTxTimeoutMs(0);                    // 電腦沒在讀就丟掉那一行：等它會拖住感測器任務，變成假的感測器異常
  Serial0.setTxBufferSize(4096);
  Serial0.begin(115200);
  pinMode(XIAO_EN_PIN, OUTPUT);                // 相機板先有電，才接上它的 UART：不能把訊號送進沒電的晶片
  digitalWrite(XIAO_EN_PIN, HIGH);
  delay(10);
  Serial1.setRxBufferSize(1024);
  Serial1.setTxBufferSize(4096);
  Serial1.begin(XIAO_BAUD, SERIAL_8N1, XIAO_RX_PIN, XIAO_TX_PIN);

  settingsLoad();
  houseBegin();
  xTaskCreatePinnedToCore(controlTask, "control", 8192, nullptr, 5, nullptr, 1);
  sensorsBegin();
  oledSplash();                                // 螢幕初始化較慢，放在控制與感測任務啟動之後
  delay(300);
  outf("# TouchSense 感測端 %u.%u.%u，重啟原因 %d。輸入 help 看指令", ts::FW_MAJOR, ts::FW_MINOR, ts::FW_PATCH, (int)esp_reset_reason());
}

void loop() {
  consoleTick();
  selftestTick(millis());
  announceTick();
  houseTick(millis());
  delay(10);
}
