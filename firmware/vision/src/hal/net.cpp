// Wi-Fi、兩個 WebSocket 伺服器（81 控制、82 影像）與手機測試頁（HTTP 80）。各用一個任務，影像塞車時不會擋到控制與心跳。
#include <ESPmDNS.h>
#include <Preferences.h>
#include <WebSocketsServer.h>
#include <WiFi.h>
#include <esp_http_server.h>
#include <esp_mac.h>
#include <esp_wifi.h>
#include <esp_wifi_ap_get_sta_list.h>
#include <lwip/sockets.h>
#include <mbedtls/base64.h>
#include "hal.h"
#include "page.h"

// 同一時間只服務一個用戶端，新的取代舊的。送出和斷線都不用函式庫的 sendBIN、disconnect：
// 對方不收的時候，它們會等緩衝區空出來，最多卡住 10 秒。
class OneClientServer : public WebSocketsServer {
 public:
  typedef void (*OnMessage)(const uint8_t* data, size_t len);
  OneClientServer(uint16_t port, OnMessage cb) : WebSocketsServer(port), cb_(cb) {
    onEvent([this](uint8_t num, WStype_t type, uint8_t* data, size_t len) {
      if (type == WStype_CONNECTED) {
        int old = current_;
        current_ = num;
        okAt_ = millis();
        if (old >= 0 && old != num) {
          static const uint8_t BYE[] = {0x88, 2, 1000 >> 8, 1000 & 0xFF};   // 關閉碼 1000 = 被取代，測試頁收到就不自動重連
          send(_clients[old].tcp->fd(), BYE, sizeof(BYE), MSG_DONTWAIT);
          clientDisconnect(&_clients[old]);
        }
      } else if (type == WStype_DISCONNECTED) {
        if (num == current_) current_ = -1;
      } else if (type == WStype_BIN && num == current_ && cb_) {
        cb_(data, len);
      }
    });
  }
  bool hasClient() const { return current_ >= 0; }
  IPAddress ip() { return remoteIP((uint8_t)current_); }
  void drop() { if (current_ >= 0) clientDisconnect(&_clients[current_]); }

  // 每秒一次。只連上、一直沒送握手的連線也要關：函式庫不會清掉它，5 個位置佔滿後就再也連不上
  void tidy(bool linkDown) {
    if (linkDown) drop();
    for (WSclient_t& c : _clients)
      if (c.status == WSC_HEADER && millis() - c.lastPing > 5000) clientDisconnect(&c);   // lastPing：連上的時間；手機自己也只等 5 秒
  }

  // 送一則二進位訊息。payload 前面要留 WEBSOCKETS_MAX_HEADER_SIZE bytes 給外框。緩衝區滿了就整則丟掉；
  // 送到一半卡住超過 STALL_MS，或連續 3 秒都送不出去，就斷線讓對方重連。
  bool sendBinary(uint8_t* payload, size_t len) {
    if (current_ < 0 || !_clients[current_].tcp) return false;
    int fd = _clients[current_].tcp->fd();
    if (fd < 0) return false;
    uint8_t head[WEBSOCKETS_MAX_HEADER_SIZE];
    const size_t h = createHeader(head, WSop_binary, len, false, nullptr, true);
    const uint8_t* data = (const uint8_t*)memcpy(payload - h, head, h);
    len += h;
    size_t done = 0;
    uint32_t at = millis();
    while (done < len) {
      int n = send(fd, data + done, len - done, MSG_DONTWAIT);
      if (n > 0) {
        done += n;
        at = okAt_ = millis();
        continue;
      }
      if (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK) { drop(); return false; }
      if (done == 0) {
        if (millis() - okAt_ > 3000) drop();
        return false;
      }
      if (millis() - at > STALL_MS) { drop(); return false; }
      delay(1);
    }
    return true;
  }

 private:
  static const uint32_t STALL_MS = 1500;           // 手機 2 秒沒收到資料才會放棄，斷得比它早就好
  OnMessage cb_;
  int current_ = -1;
  uint32_t okAt_ = 0;
};

static Preferences prefs;
static String apName;
static std::atomic<bool> apMode{true};

// 手機離開熱點（或 XIAO 掉出 Wi-Fi）：不等 TCP 逾時就斷線。要當場查，用存起來的舊值會誤斷剛連上的用戶端
static bool linkDown() { return apMode ? WiFi.softAPgetStationNum() == 0 : WiFi.status() != WL_CONNECTED; }

// ------------------------------------------------------------------ 80：手機測試頁。只送出一個固定的網頁，測試都走 81
static httpd_handle_t httpd = nullptr;

static esp_err_t onPage(httpd_req_t* r) {
  httpd_resp_set_type(r, "text/html; charset=utf-8");
  httpd_resp_set_hdr(r, "Cache-Control", "no-cache");
  httpd_resp_set_hdr(r, "Connection", "close");
  return httpd_resp_send(r, TEST_PAGE, sizeof(TEST_PAGE) - 1);
}

static void pageBegin() {
  httpd_config_t c = HTTPD_DEFAULT_CONFIG();
  c.task_priority = 1;                             // 最低，不影響影像與控制
  c.core_id = 0;
  c.max_open_sockets = 3;
  c.lru_purge_enable = true;
  if (httpd_start(&httpd, &c) != ESP_OK) { httpd = nullptr; outf("# 測試頁無法啟動"); return; }
  httpd_uri_t page = {};
  page.uri = "/";
  page.method = HTTP_GET;
  page.handler = onPage;
  httpd_register_uri_handler(httpd, &page);
}

// ------------------------------------------------------------------ 81：控制
static void onCtrl(const uint8_t* data, size_t len) {
  if (len && len <= ts::WS_FRAME_HEAD + ts::MAX_PAYLOAD_TO_SENSOR) xMessageBufferSend(toSensorQueue, data, len, 0);
}
static OneClientServer ctrl(81, onCtrl);

static int8_t phoneRssi() {                        // 熱點可能連著兩台，要找有控制連線的那一台
  if (!ctrl.hasClient()) return 0;
  if (!apMode) return (int8_t)WiFi.RSSI();
  wifi_sta_list_t list;
  wifi_sta_mac_ip_list_t ips;
  if (esp_wifi_ap_get_sta_list(&list) != ESP_OK || list.num == 0) return 0;
  if (esp_wifi_ap_get_sta_list_with_ip(&list, &ips) == ESP_OK)
    for (int i = 0; i < ips.num; i++)
      if (ips.sta[i].ip.addr == (uint32_t)ctrl.ip()) return list.sta[i].rssi;
  return list.sta[0].rssi;                         // 手機自己設固定 IP 時查不到位址
}

static void ctrlTask(void*) {
  static uint8_t buf[WEBSOCKETS_MAX_HEADER_SIZE + ts::WS_FRAME_HEAD + ts::MAX_PAYLOAD];
  uint8_t* const msg = buf + WEBSOCKETS_MAX_HEADER_SIZE;
  uint32_t rssiAt = 0;
  ctrl.begin();
  for (;;) {
    ctrl.loop();
    shared.phoneCtrl = ctrl.hasClient();
    for (size_t n; (n = xMessageBufferReceive(toPhoneQueue, msg, sizeof(buf) - WEBSOCKETS_MAX_HEADER_SIZE, 0)) > 0;)
      if (ctrl.hasClient() && !ctrl.sendBinary(msg, n)) shared.ctrlDropped++;
    if (millis() - rssiAt >= 1000) {
      rssiAt = millis();
      shared.rssi = phoneRssi();
      ctrl.tidy(linkDown());
    }
    if (shared.saving && shared.videoStopped) {
      ctrl.drop();
      ctrl.close();
      if (httpd) httpd_stop(httpd);
      shared.phoneCtrl = false;
      shared.rssi = 0;
      WiFi.mode(WIFI_OFF);
      setCpuFrequencyMhz(80);                      // 只剩心跳，省電；UART 用 XTAL 時鐘，鮑率不受影響
      vTaskDelete(nullptr);                        // 電量恢復時整塊板子重開，見 vision.ino
    }
    delay(2);
  }
}

// ------------------------------------------------------------------ 82：影像
static OneClientServer video(82, nullptr);

static void usbFrame(const uint8_t* jpeg, size_t len) {   // 一行一張，測試面板.html 可以直接看
  size_t cap = (len + 2) / 3 * 4 + 8, n = 0;
  uint8_t* b = (uint8_t*)ps_malloc(cap);
  if (!b) return;
  memcpy(b, "@J ", 3);
  if (mbedtls_base64_encode(b + 3, cap - 3, &n, jpeg, len) == 0) {
    b[3 + n] = '\n';
    Serial.write(b, n + 4);
  }
  free(b);
}

static void videoTask(void*) {
  constexpr size_t CAP = 250 * 1024;
  uint8_t* const buf = (uint8_t*)ps_malloc(WEBSOCKETS_MAX_HEADER_SIZE + ts::WS_VIDEO_HEAD + CAP);
  uint8_t* const msg = buf + WEBSOCKETS_MAX_HEADER_SIZE;
  uint8_t* const jpeg = msg + ts::WS_VIDEO_HEAD;
  uint16_t frameId = 0;
  bool cam = false;
  int misses = 0, discard = 0;
  uint32_t triedAt = 0, grabAt = 0, secondAt = 0, sentThisSecond = 0;
  video.begin();
  for (;;) {
    uint32_t now = millis();
    video.loop();
    shared.phoneVideo = video.hasClient();
    if (now - secondAt >= 1000) {
      shared.fps = (uint8_t)min<uint32_t>(sentThisSecond * 1000 / (now - secondAt), 255);
      sentThisSecond = 0;
      secondAt = now;
      video.tidy(linkDown());
    }
    if (shared.saving) {
      video.drop();
      video.close();
      if (cam) cameraEnd();
      shared.camOk = shared.phoneVideo = false;
      shared.fps = 0;
      shared.videoStopped = true;
      vTaskDelete(nullptr);
    }
    if (!cam) {
      if (buf && (!triedAt || now - triedAt >= 3000)) {
        cam = cameraBegin();
        triedAt = millis();
        misses = 0;
        shared.camNow = 0;                         // 逼下面重新套用設定
        if (!cam) outf("# 相機初始化失敗，3 秒後再試：檢查相機排線與擴充板是否壓緊");
      }
      delay(5);
      continue;
    }
    uint32_t wanted = shared.camWanted;
    if (wanted != shared.camNow) {
      cameraApply(unpackCam(wanted));
      shared.camNow = wanted;
      discard = 2;                                 // 切換當下的前兩幀可能是舊設定或壞的
    }

    uint32_t period = video.hasClient() ? 1000 / unpackCam(wanted).fps : shared.usbVideo ? 250 : 500;   // 沒人看時只確認相機還活著
    if (now - grabAt < period) { delay(1); continue; }
    grabAt = now - grabAt < 2 * period ? grabAt + period : now;

    camera_fb_t* f = esp_camera_fb_get();
    shared.camOk = f != nullptr;                   // 取像當下就判斷：之後送得慢，不能算成相機壞掉
    if (!f) {                                      // 4 秒都沒有影像
      if (++misses >= 3) { cameraEnd(); cam = false; }
      continue;
    }
    misses = 0;
    frameId++;
    const size_t len = f->len;                     // 驅動程式只交出頭尾完整的 JPEG
    uint32_t capture = (uint32_t)(f->timestamp.tv_sec * 1000ULL + f->timestamp.tv_usec / 1000);   // 和 millis() 同一個時鐘
    if (len <= CAP) memcpy(jpeg, f->buf, len);
    esp_camera_fb_return(f);                       // 先還給相機，傳送慢的時候才不會拖住它
    if (len > CAP) continue;
    shared.jpegBytes = len;
    if (discard > 0) { discard--; continue; }
    if (shared.usbVideo) usbFrame(jpeg, len);
    if (!video.hasClient()) continue;

    ts::put16(msg, frameId);
    ts::put32(msg + 2, capture);
    if (video.sendBinary(msg, ts::WS_VIDEO_HEAD + len)) { shared.framesSent++; sentThisSecond++; }
    else shared.framesSkipped++;
  }
}

// ------------------------------------------------------------------ Wi-Fi
static bool joinWifi() {
  String ssid = prefs.getString("ssid");
  if (!ssid.length()) return false;
  outf("# 連到 Wi-Fi「%s」…", ssid.c_str());
  WiFi.mode(WIFI_STA);
  WiFi.setHostname("touchsense");
  WiFi.setSleep(false);                            // 省電模式會讓延遲忽大忽小
  WiFi.begin(ssid.c_str(), prefs.getString("pw").c_str());
  for (uint32_t t0 = millis(); millis() - t0 < 15000; delay(100))
    if (WiFi.status() == WL_CONNECTED) return true;
  WiFi.disconnect(true);
  return false;
}

void netBegin() {
  prefs.begin("net");
  uint8_t mac[6];
  esp_read_mac(mac, ESP_MAC_WIFI_SOFTAP);
  char name[24];
  snprintf(name, sizeof(name), "TouchSense-%02X%02X", mac[4], mac[5]);
  apName = name;
  if (prefs.getBool("sta", false)) {
    apMode = !joinWifi();
    if (apMode) outf("# 連不上，改開熱點");
    else MDNS.begin("touchsense");
  }
  if (apMode) {
    WiFi.mode(WIFI_AP);
    WiFi.softAP(apName.c_str(), prefs.getString("appw", AP_PASS_DEFAULT).c_str(), AP_CHANNEL, 0, 2);   // 2 台：手機重連時舊的可能還沒離開
  }
  xTaskCreatePinnedToCore(ctrlTask, "ctrl", 8192, nullptr, 4, nullptr, 0);
  xTaskCreatePinnedToCore(videoTask, "video", 8192, nullptr, 2, nullptr, 1);
  pageBegin();
  outf("# %s", netStatus().c_str());
}

String netStatus() {
  if (shared.saving) return "低電量，Wi-Fi 與相機已關閉";
  if (apMode) return "熱點 " + apName + "，測試頁 http://" + WiFi.softAPIP().toString();
  return "已連到 " + WiFi.SSID() + "，測試頁 http://" + WiFi.localIP().toString() + "（或 http://touchsense.local）";
}

void netTest() {
  if (shared.saving) outf("@R wifi FAIL 低電量，Wi-Fi 已關閉");
  else if (apMode) outf("@R wifi INFO 熱點 %s 已開，連上的裝置 %u 台", apName.c_str(), (unsigned)WiFi.softAPgetStationNum());
  else if (WiFi.status() == WL_CONNECTED) outf("@R wifi %s 已連到 %s，訊號 %d dBm", WiFi.RSSI() > -80 ? "PASS" : "FAIL", WiFi.SSID().c_str(), (int)WiFi.RSSI());
  else outf("@R wifi FAIL 連不上 Wi-Fi：檢查天線是否扣上");
}

void netCommand(const String& cmd, const String& arg) {
  if (cmd == "ssid") { prefs.putString("ssid", arg); outf("# 已存 Wi-Fi 名稱「%s」", arg.c_str()); }
  else if (cmd == "pw") { prefs.putString("pw", arg); outf("# 已存 Wi-Fi 密碼（%u 個字）", (unsigned)arg.length()); }
  else if (cmd == "appw") {
    if (arg.length() < 8 || arg.length() > 63) { outf("# 熱點密碼要 8 到 63 個字"); return; }
    prefs.putString("appw", arg);
    outf("# 已存熱點密碼，重新開機後生效");
  } else if (cmd == "mode" && (arg == "sta" || arg == "ap")) {
    prefs.putBool("sta", arg == "sta");
    outf("# 重新開機，改成%s", arg == "sta" ? "連現有 Wi-Fi" : "自己開熱點");
    delay(200);
    ESP.restart();
  } else outf("# 用法：mode ap｜mode sta");
}
