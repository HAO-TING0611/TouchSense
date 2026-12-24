# 觸見（TouchSense）通訊協定規格

> **協定版本**：1（`PROTO_VERSION = 1`）
> **用途**：感測端韌體、影像端韌體與手機 App 三份程式共用的訊息格式正本。三邊只要各自照本文件實作，就必須能夠互通。
> **日期**：2026/12/03
> 標記 **【待驗證】** 的數值須在硬體上實測後才能定案。標記 **【建議】** 的項目不是互通的必要條件，可以調整。

修改協定時，必須同時修改下列檔案，並重新產生 `protocol/vectors/`：

- `protocol/PROTOCOL.md` 與 `protocol/tools/gen_vectors.py`
- 感測端韌體：`firmware/sensor/src/core/protocol.h`
- 影像端韌體：`firmware/vision/src/core/protocol.h`
- App：`app/src/main/java/edu/saihs/touchsense/link/GloveProtocol.kt`
- 電腦工具：`tools/pc_vision/link.py` 與 `tools/fake_glove/fake_glove.py`

---

## 1. 範圍與用語

本文件規定三段連線中「自訂」的兩段：感測端與 XIAO 之間的 UART，以及 XIAO 與手機之間的兩條 WebSocket。感測器的 I2C 讀取不在本文件範圍內。

| 名稱 | 指的是 |
| --- | --- |
| 感測端 | ESP32-S3 N16R8，唯一的決策者 |
| XIAO | XIAO ESP32S3 Sense（影像端），只負責相機與轉送 |
| 手機 | Android App |

用語：

- 「**必須**」「**不得**」是規範性要求，不遵守就可能無法互通。
- 「**應**」是強烈建議，有充分理由時可以不照做。
- 「**可以**」表示選擇性的行為。

資料表示法：

- 型別以 C 的固定寬度型別表示：`uint8_t`、`int8_t`、`uint16_t`、`int16_t`、`uint32_t`、`int32_t`。
- **所有多位元組整數都是小端序（little-endian）**，CRC 也是。
- payload 內的欄位緊密排列，沒有對齊用的填充位元組。表格中的「位移」是從 payload 第一個位元組起算的位元組數。
- 標示為 `reserved` 的欄位與位元，發送端必須填 0，接收端必須忽略。
- 時間戳都是各裝置自己開機後經過的毫秒數（`millis()`），約 49.7 天後回繞。感測端、XIAO 與手機的時鐘**互不同步**；需要跨裝置比較時間時，依第 8.15 節的做法換算。

---

## 2. 版本與相容性

### 2.1 版本號放在哪裡

協定版本是一個 `uint8_t`，目前為 **1**。封包標頭沒有版本欄位，版本號放在下列三種週期性訊息的 **payload 第 0 個位元組**：

| 訊息 | 發送者 | 誰會讀到 |
| --- | --- | --- |
| `0x01` STATUS | 感測端 | 手機 |
| `0x40` HEARTBEAT | 感測端 | XIAO |
| `0x41` HEARTBEAT | XIAO | 感測端、手機 |

以後的任何版本都**必須**保持兩件事不變，舊版程式才有辦法發現自己遇到了新版：

1. 第 5.1 節的 UART 封包外框（SOF、`type`、`seq`、`len`、`crc`）與第 5.4 節的 WebSocket 81 外框。
2. 上表三種訊息的 `type` 值，以及它們 payload 第 0 個位元組是協定版本。

如果連外框都必須更改，新版**必須**改用不同的 SOF 值，讓舊版接收端永遠同步不到新版封包。

手機沒有發送版本號的訊息。相容性由手機負責檢查：手機讀得到感測端與 XIAO 的版本，由它決定要不要送出指令。

### 2.2 什麼樣的修改要升版

| 修改 | 是否要把 `PROTO_VERSION` 加 1 |
| --- | --- |
| 更改既有欄位的位移、型別、單位或意義 | 是 |
| 移除訊息、更改既有 `type` 的意義、更改列舉值的既有數值 | 是 |
| 更改外框、CRC、鮑率、轉送規則、逾時數值 | 是 |
| 新增訊息種類（使用未用過的 `type`） | 否 |
| 在既有 payload **尾端**新增欄位 | 否 |
| 新增列舉值、新增參數編號、啟用原本保留的位元 | 否 |

不升版的修改只在本文件的修訂紀錄中記錄。為了讓這類修改不會弄壞舊程式，所有接收端**必須**遵守：

- 收到不認得的 `type`：忽略該訊息（XIAO 仍然依第 6.1 節轉送）。
- 收到的 `len` **小於**該訊息需要的長度：丟棄該訊息。
- 收到的 `len` **大於**該訊息需要的長度：照常解析前面認得的部分，忽略多出來的尾端位元組。LOG 例外，它的文字佔滿剩餘長度。
- 收到不認得的列舉值：不得當機。手機顯示為「未知」；感測端忽略該筆內容（例如忽略類別不認得的那一筆偵測、忽略模式不認得的 MODE_SET）。

### 2.3 版本不符時的行為

| 判定者 | 判定依據 | 版本不符時必須做的事 |
| --- | --- | --- |
| 感測端 | `0x41` 的 `proto_ver` 與自己不同 | 設定錯誤旗標 `ERR_PROTO_MISMATCH`；連線狀態維持 STANDALONE；忽略所有從 UART 收到的 `type < 0x40` 訊息；繼續發送 STATUS 與 `0x40` HEARTBEAT；不因此重啟 XIAO。 |
| XIAO | `0x40` 的 `proto_ver` 與自己不同 | 在 `0x41` 的 `flags` 設定 `XF_PROTO_MISMATCH`；轉送與影像照常運作（XIAO 不解讀被轉送的 payload）。 |
| 手機 | STATUS 或 `0x41` 的 `proto_ver` 與自己不同 | 不得送出任何 `0x20`–`0x26` 與 `0x42` 訊息；除了這兩種訊息的版本欄位之外不解讀其他 payload；向使用者顯示「韌體與 App 版本不相容」。可以繼續顯示影像。 |

手機停止送出 VISION_RESULT 之後，感測端會在 500 ms 內把視覺結果視為過期（第 10.2 節），系統自然降級，不會出現「用錯誤格式解讀出假警示」的情況。

---

## 3. 連線總覽

```mermaid
flowchart LR
    A["感測端<br/>ESP32-S3 N16R8"]
    B["XIAO ESP32S3 Sense<br/>WiFi AP 192.168.4.1"]
    P["手機 App"]
    A <-->|"UART 460800 8N1<br/>SOF + 外框 + CRC"| B
    B <-->|"WebSocket 81（控制）<br/>外框，不含 SOF 與 CRC"| P
    B -->|"WebSocket 82（影像）<br/>frame_id + capture_ms + JPEG"| P
```

| 連線 | 位址 | 方向 | 內容 |
| --- | --- | --- | --- |
| UART | 第 4 節 | 雙向 | 第 5.1 節的封包 |
| WebSocket 81 | `ws://192.168.4.1:81/` | 雙向 | 第 5.4 節的訊息；只使用二進位訊息 |
| WebSocket 82 | `ws://192.168.4.1:82/` | 只有 XIAO → 手機 | 第 5.5 節的影像訊息 |

XIAO 是 WebSocket 伺服器，手機是用戶端。每個埠同一時間只服務一個用戶端；新的連線建立時，XIAO **必須**關閉同一個埠上的舊連線（手機重連時舊的 TCP 連線可能還沒逾時）。兩個埠上收到的文字訊息一律忽略。開發用的 STA 模式只改變 IP 位址，埠號與訊息格式不變。

---

## 4. UART 實體層

| 項目 | 值 |
| --- | --- |
| 鮑率 | 460800 bps |
| 格式 | 8 個資料位元、無同位、1 個停止位元（8N1），LSB 先送，閒置為高電位 |
| 邏輯準位 | 3.3 V |
| 流量控制 | 無（沒有 RTS/CTS，也不使用 XON/XOFF） |
| 容量 | 每個位元組佔 10 個位元時間，所以是 46080 bytes/s |

| 訊號 | 感測端 | 串聯電阻 | XIAO |
| --- | --- | --- | --- |
| 感測端 → XIAO（網路 `U_TX`） | UART1 TX = GPIO 17 | R1 1 kΩ | D7 = GPIO 44（RX） |
| XIAO → 感測端（網路 `U_RX`） | UART1 RX = GPIO 18 | R2 1 kΩ | D6 = GPIO 43（TX） |

實作注意事項：

- XIAO 的 GPIO 43／44 是 ESP32-S3 的 UART0，也就是 ROM 與 bootloader 輸出開機訊息的腳位。**XIAO 上電時會以 115200 bps 從 GPIO 43 送出一段開機文字**，感測端以 460800 bps 接收時會看到一段亂碼。接收端不得假設收到的第一個位元組就是 SOF，必須照第 5.7 節處理。
- XIAO 的韌體在開機完成後**不得**再往這個 UART 輸出任何除錯文字；除錯輸出請改走 USB CDC。
- 一個 THERMAL_FRAME 封包有 1544 bytes。Arduino-ESP32 的 UART 接收緩衝區預設只有 256 bytes，XIAO **必須**在 `begin()` 之前把接收緩衝區設為至少 2048 bytes，否則大封包會被截斷。
- XIAO 斷電期間感測端如何處理 TX 與 RX 腳，見第 10.4 節。

---

## 5. 封包格式

### 5.1 UART 封包

| 位移 | 欄位 | 長度 | 說明 |
| ---: | --- | ---: | --- |
| 0 | SOF | 2 | 固定為 `0xAA 0x55`（先送 `0xAA`） |
| 2 | `type` | 1 | 訊息種類（第 8 節） |
| 3 | `seq` | 1 | 序號（第 6.2 節） |
| 4 | `len` | 2 | payload 的位元組數，`uint16_t` 小端序 |
| 6 | payload | `len` | 內容 |
| 6 + `len` | `crc` | 2 | CRC-16/CCITT-FALSE，`uint16_t` 小端序（**先送低位元組**） |

一個封包的總長度是 `len + 8` bytes。

### 5.2 CRC

演算法是 **CRC-16/CCITT-FALSE**，參數如下，不得使用其他變體（例如 XMODEM 的初始值是 0，KERMIT 會反射位元，兩者的結果都不同）：

| 參數 | 值 |
| --- | --- |
| 寬度 | 16 bits |
| 多項式 | `0x1021` |
| 初始值 | `0xFFFF` |
| 輸入反射 | 否 |
| 輸出反射 | 否 |
| 最後 XOR | `0x0000` |
| 檢查值 | 輸入 ASCII 字串 `"123456789"`（9 bytes）時，結果為 `0x29B1` |

**計算範圍**是從 `type` 到 payload 的最後一個位元組，也就是 `type`、`seq`、`len`（2 bytes）與整個 payload，共 `len + 4` bytes。SOF 與 `crc` 本身不計入。

**線上順序**是先低位元組、後高位元組。例如計算結果為 `0x29B1` 時，線上依序出現 `0xB1`、`0x29`。

參考實作（逐位元計算，可以改成查表，但結果必須相同）：

```c
uint16_t crc16_ccitt_false(const uint8_t *data, size_t len) {
    uint16_t crc = 0xFFFF;
    for (size_t i = 0; i < len; i++) {
        crc ^= (uint16_t)data[i] << 8;
        for (int b = 0; b < 8; b++) {
            crc = (crc & 0x8000) ? (uint16_t)((crc << 1) ^ 0x1021) : (uint16_t)(crc << 1);
        }
    }
    return crc;
}
```

三邊的實作都必須通過下列檢查：

| 輸入 | 結果 |
| --- | --- |
| `"123456789"` | `0x29B1` |
| 空輸入（0 bytes） | `0xFFFF` |
| `22 13 01 00 FF`（`22_param_get.uart.bin` 的 `type` 到 payload） | `0xF480`，線上為 `80 F4` |

### 5.3 長度上限

| 常數 | 值 | 說明 |
| --- | ---: | --- |
| `MAX_PAYLOAD` | 1536 | 任何訊息的 payload 上限，等於 THERMAL_FRAME 的長度。最大的 UART 封包是 1544 bytes。 |
| `MAX_PAYLOAD_TO_SENSOR` | 64 | 往感測端方向（手機 → 感測端、XIAO → 感測端）的 payload 上限。 |

發送端不得送出超過上限的 payload。接收端收到 `len` 超過上限的標頭時，必須把它當成假的 SOF（第 5.7 節步驟 4）。感測端使用 64 作為上限；這個方向目前最長的訊息是 27 bytes。往感測端方向的流量很少，使用較小的上限可以避免假 SOF 讓接收端長時間等不到資料。

### 5.4 WebSocket 81（控制）

一則二進位 WebSocket 訊息恰好是一個協定訊息，內容是 UART 封包去掉 SOF 與 `crc`：

| 位移 | 欄位 | 長度 |
| ---: | --- | ---: |
| 0 | `type` | 1 |
| 1 | `seq` | 1 |
| 2 | `len` | 2 |
| 4 | payload | `len` |

WebSocket 已經分好訊息邊界，TCP 已經做了校驗，所以不需要 SOF 與 CRC。`len` 欄位仍然保留，而且**必須**等於 WebSocket 訊息長度減 4；不相等的訊息必須丟棄。一則 WebSocket 訊息不得包含兩個協定訊息。

### 5.5 WebSocket 82（影像）

只有 XIAO → 手機方向。一則二進位 WebSocket 訊息是一張影像：

| 位移 | 型別 | 欄位 | 說明 |
| ---: | --- | --- | --- |
| 0 | `uint16_t` | `frame_id` | 幀編號。XIAO 每從相機取得一幀就加 1（不論這一幀最後有沒有送出），65535 之後回到 0。 |
| 2 | `uint32_t` | `capture_ms` | XIAO 取得這一幀時的 `millis()`。 |
| 6 | `uint8_t[]` | `jpeg` | 一張完整的 JPEG，從 `FF D8` 開始到 `FF D9` 結束。長度是 WebSocket 訊息長度減 6。 |

- 這個標頭沒有 `type`、`seq`、`len`。`capture_ms` 的位移是 2，不是 4 的倍數，解析時請逐位元組組合，不要把緩衝區直接轉型成結構。
- 因為 XIAO 在手機來不及收時會丟掉舊幀，手機看到的 `frame_id` 可以不連續；跳過的編號就是被丟掉的幀數。
- JPEG 必須已經是第 7.9 節定義的畫面方向。需要翻轉時由 XIAO 設定相機（`set_vflip`／`set_hmirror`），手機不做旋轉。
- 手機必須能接收至少 256 KiB 的訊息【建議】。

### 5.6 發送端的要求

1. 一個封包的所有位元組必須連續送出，封包內相鄰兩個位元組的間隔不得超過 5 ms。不同封包的位元組不得交錯；UART 的寫入必須由單一任務負責，或以互斥鎖保護整個封包。
2. 兩個封包之間不需要間隔。
3. 佇列中同時有多個封包等待時，應先送 HEARTBEAT、STATUS、EVENT、PARAM_VALUE，再送 TOF_FRAME、THERMAL_FRAME、IMU_BATCH、LOG。一個 THERMAL_FRAME 封包要佔用線路 33.5 ms，排在它後面的封包會被延後這麼久。
4. TOF_FRAME 與 THERMAL_FRAME 在佇列中等待時如果已經有更新的一幀，應丟棄舊的那一幀，不要累積。

### 5.7 接收端的重新同步

接收端必須準備一個至少能放下最大封包的緩衝區（XIAO 為 1544 bytes，感測端為 72 bytes），並依下列步驟處理收到的位元組：

1. **找 SOF**：在緩衝區中尋找相鄰的 `0xAA 0x55`。SOF 之前的位元組全部丟棄。注意 `AA AA 55` 這種情況，SOF 是後兩個位元組。
2. **等標頭**：等到 SOF 之後的 4 個位元組到齊，取出 `type`、`seq` 與 `len`。
3. **檢查長度**：如果 `len` 沒有超過該方向的上限（第 5.3 節），前往步驟 5。
4. **放棄這個候選**：只丟棄這個 SOF 的第一個位元組（`0xAA`），從它的下一個位元組開始回到步驟 1。**不得**一次丟掉 `len` 所宣稱的整段長度，因為假的 SOF 所宣稱的範圍內可能有真正的封包。
5. **等內容**：等到 payload 與 `crc` 共 `len + 2` 個位元組到齊。等待期間如果超過 **20 ms** 沒有收到任何新的位元組，視為假 SOF，依步驟 4 處理。
6. **驗 CRC**：依第 5.2 節計算 `type` 到 payload 結尾的 CRC，與收到的 `crc`（小端序）比較。
7. **相符**：把 `type`、`seq`、payload 交給上層，從緩衝區移除整個封包，回到步驟 1。
8. **不符**：把 CRC 錯誤計數加 1，依步驟 4 處理。

補充說明：

- **不做重傳**。CRC 錯誤的封包直接放棄，由第 9.3 節與第 10.3 節的確認機制處理需要送達的指令。
- 步驟 5 的 20 ms 逾時與第 5.3 節的 64 bytes 上限，是為了流量很低的 XIAO → 感測端方向而設。這個方向常態下每秒只有 480 個位元組（第 11 節）；如果兩者都沒有，一個宣稱 1536 bytes 的假 SOF 會讓感測端等待約 3 秒才能湊滿長度，足以觸發第 10.2 節的心跳逾時。因為第 5.6 節要求封包內的位元組間隔不超過 5 ms，真正的封包不會被這個逾時誤殺。
- 開機亂碼、XIAO 上電與斷電時的線路雜訊、以及 UART 的 framing error 都只會產生「SOF 之前的垃圾」或「CRC 不符的候選」，上述步驟已經涵蓋，不需要另外處理。
- `protocol/vectors/90_resync_stream.uart.bin` 是這個演算法的測試資料，預期結果列在第 12 節。

---

## 6. 轉送規則與序號

### 6.1 轉送規則

`type` 把訊息分成兩類：

| `type` 範圍 | 類別 | XIAO 的處理 |
| --- | --- | --- |
| `0x00`–`0x3F` | 端對端訊息（感測端 ↔ 手機） | 原樣轉送，不解讀 payload |
| `0x40`–`0xFF` | 鄰居訊息（XIAO 與感測端之間，或 XIAO 與手機之間） | 不轉送，由 XIAO 自己產生或處理 |

XIAO 必須照下列規則處理：

1. **UART → WebSocket 81**：從 UART 收到 CRC 正確且 `type < 0x40` 的封包時，去掉 SOF 與 `crc`，把剩下的 `type | seq | len | payload` 原封不動送到 WebSocket 81。`seq` 不得更改。WebSocket 81 沒有用戶端、或送出緩衝區已滿時，直接丟棄這個訊息；不得因此停止讀取 UART。
2. **WebSocket 81 → UART**：從 WebSocket 81 收到二進位訊息時，先檢查訊息至少 4 bytes、`len` 等於訊息長度減 4、而且 `len` 不超過 `MAX_PAYLOAD_TO_SENSOR`；不符合就丟棄。符合而且 `type < 0x40` 時，加上 SOF 與重新計算的 `crc` 後送到 UART，`type`、`seq`、`len`、payload 都不得更改。
3. **不轉送**：`type ≥ 0x40` 的訊息不論從哪一邊收到都不轉送。從 UART 收到的 `0x40` 由 XIAO 自己處理；從 WebSocket 81 收到的 `0x42` 由 XIAO 自己處理；其他的忽略。
4. XIAO 不檢查端對端訊息的方向，也不檢查 `type` 是否有定義。將來新增的端對端訊息不需要修改 XIAO 的韌體。

`0x41` HEARTBEAT 是 XIAO 自己產生的訊息，同一份內容每 200 ms 送到 UART 一次，也送到 WebSocket 81 一次（第 8.15 節）。

### 6.2 序號（`seq`）

`seq` 是一個 `uint8_t`，由**最初產生訊息的那一方**填入，轉送時不變。接收端只用它來統計掉了幾個訊息，不用它來排序、去除重複或配對回覆。

每個發送者維護下列計數器，全部從 0 開始，每送出一個訊息就把對應的計數器加 1，255 之後回到 0：

| 發送者 | 計數器 | 涵蓋的 `type` | 誰看得到 |
| --- | --- | --- | --- |
| 感測端 | 端對端 | `0x01`–`0x08` | XIAO、手機 |
| 感測端 | 鄰居 | `0x40` | XIAO |
| 手機 | 端對端 | `0x20`–`0x26` | XIAO、感測端 |
| 手機 | 鄰居 | `0x42` | XIAO |
| XIAO | 鄰居 | `0x41` | 感測端、手機（兩邊收到的是同一個 `seq`） |

端對端與鄰居必須使用不同的計數器。如果共用同一個計數器，手機會因為看不到感測端的 `0x40` 而每秒誤算 5 次掉包。

接收端的統計方式：對每一個看得到的計數器記住上一次收到的 `seq`（記為 `last`），收到新訊息時計算 `d = (seq − last) mod 256`。

| 情況 | 處理 |
| --- | --- |
| 這個計數器的第一個訊息（開機後、WebSocket 重新連線後、XIAO 重新上電後） | 不算掉包，只記住 `seq` |
| 距離上一個訊息已經超過 1000 ms | 不算掉包，只記住 `seq` |
| `d = 1` | 沒有掉包 |
| `2 ≤ d ≤ 127` | 掉了 `d − 1` 個訊息，累加到掉包計數 |
| `d = 0` 或 `d ≥ 128` | 視為對方重新啟動或順序異常，不算掉包，只記住 `seq` |

不論哪一種情況，訊息本身都照常處理。回繞不需要特別處理，`mod 256` 已經涵蓋（上一個是 255、這一個是 0 時 `d = 1`）。一次連續掉 127 個以上的訊息時無法正確計數，這種情況會先被心跳逾時發現。

感測端把自己的統計放在 STATUS 的 `uart_crc_err` 與 `uart_seq_lost`，XIAO 放在 `0x41` 的同名欄位，手機因此看得到 UART 兩個方向的品質。

---

## 7. 列舉值

所有列舉值都是 `uint8_t`，除非另外註明。表中沒有列出的數值保留給未來使用。

### 7.1 生命週期狀態 `lifecycle`

| 值 | 名稱 | 說明 |
| ---: | --- | --- |
| 0 | `LC_INIT` | 開機初始化 |
| 1 | `LC_CALIBRATING` | 執行校正程序 |
| 2 | `LC_READY` | 待命，尚未開始任務 |
| 3 | `LC_RUNNING` | 正常運作 |
| 4 | `LC_LOW_BATTERY` | 電量低，階梯式降級中 |
| 5 | `LC_ERROR` | 感測器異常或電量耗盡，只維持最小告知功能 |
| 6 | `LC_TEST` | 測試狀態（預實驗用）。只有在這個狀態下才接受 HAPTIC_TEST；仲裁器不輸出任何樣式。進出方式見第 9.4 節。 |

### 7.2 功能開關 `info_mode`（位元遮罩）

三個功能各自獨立，可以全部開啟，也可以各自關閉。欄位名稱沿用 `info_mode`。

| 位元 | 遮罩 | 名稱 | 為 1 的意義 |
| ---: | --- | --- | --- |
| 0 | `0x01` | `FEAT_SHARP` | 尖銳物警示 |
| 1 | `0x02` | `FEAT_THERMAL` | 高溫與低溫警示；輔助抓取關閉時，另外持續回報溫度 |
| 2 | `0x04` | `FEAT_GRASP` | 輔助抓取：持續回報距離與方位 |
| 3–7 | | reserved | 感測端收到任何一個保留位元為 1 的 MODE_SET 時，忽略整則訊息 |

感測端每次開機都從 `0x07`（全部開啟）開始，不保存上一次的設定。關閉某個功能時，對應的危險警示也會停止。

### 7.3 連線狀態 `conn_state`

| 值 | 名稱 | 說明 |
| ---: | --- | --- |
| 0 | `CONN_STANDALONE` | 獨立模式 |
| 1 | `CONN_CONNECTED` | 完整模式 |

感測端判定為 CONNECTED 的條件是下列全部成立：XIAO 已上電；最近 1000 ms 內收到 `0x41`；該 `0x41` 的 `XF_PHONE_CTRL` 為 1；協定版本相符；電量階段為 `BATT_NORMAL`。任何一項不成立就是 STANDALONE。

### 7.4 電量階段 `batt_stage`

| 值 | 名稱 | 電量 | 手套的行為 |
| ---: | --- | --- | --- |
| 0 | `BATT_NORMAL` | ≥ 20% | 正常 |
| 1 | `BATT_STAGE1` | < 20% | 階段一：關閉相機與 WiFi（XIAO 斷電），強制 STANDALONE |
| 2 | `BATT_STAGE2` | < 10% | 階段二：關閉熱像 |
| 3 | `BATT_STAGE3` | < 5% | 階段三：只保留 ToF 與最小震動能力 |
| 4 | `BATT_SHUTDOWN` | < 3% | 即將強制關機 |

### 7.5 電源旗標 `power_flags`（位元遮罩）

| 位元 | 遮罩 | 名稱 | 說明 |
| ---: | --- | --- | --- |
| 0 | `0x01` | `PWR_CHARGING` | 充電中（`CHG_N` 為低） |
| 1 | `0x02` | `PWR_USB_PRESENT` | 已接上 USB 電源（`PGOOD_N` 為低） |
| 2 | `0x04` | `PWR_XIAO_POWERED` | XIAO 已上電（GPIO 40 為高） |
| 3–7 | | reserved | |

### 7.6 錯誤旗標 `error_flags`（`uint32_t` 位元遮罩）

位元為 1 表示該問題目前存在；問題消失後感測端必須把位元清為 0，除非表中另有說明。

| 位元 | 遮罩 | 名稱 | 成立條件 |
| ---: | --- | --- | --- |
| 0 | `0x00000001` | `ERR_TOF` | VL53L5CX 初始化失敗、I2C 讀取失敗，或最新資料的年齡超過 200 ms |
| 1 | `0x00000002` | `ERR_THERMAL` | MLX90640 初始化失敗、I2C 讀取失敗，或最新資料的年齡超過 500 ms。電量階段二以後刻意關閉熱像時**不**設定這個位元。 |
| 2 | `0x00000004` | `ERR_IMU` | LSM6DSOX 初始化或讀取失敗 |
| 3 | `0x00000008` | `ERR_FUEL_GAUGE` | MAX17048 初始化或讀取失敗（此時 `batt_pct` 為 255） |
| 4 | `0x00000010` | `ERR_OLED` | SH1106 沒有回應（不影響功能） |
| 5 | `0x00000020` | `ERR_XIAO_LINK` | XIAO 已上電，但超過 1000 ms 沒有收到 `0x41`。因低電量而刻意讓 XIAO 斷電時不設定。 |
| 6 | `0x00000040` | `ERR_XIAO_RESET_FAILED` | 連續 3 次重啟 XIAO 都沒有恢復心跳，已停止重試。收到正確的 `0x41` 後清除。 |
| 7 | `0x00000080` | `ERR_VISION_STALE` | 連線狀態為 CONNECTED，但超過 500 ms 沒有收到 VISION_RESULT |
| 8 | `0x00000100` | `ERR_CAMERA` | 最新的 `0x41` 顯示相機不正常（`XF_CAM_OK` 為 0） |
| 9 | `0x00000200` | `ERR_PROTO_MISMATCH` | `0x41` 的協定版本與感測端不同 |
| 10 | `0x00000400` | `ERR_NVS` | 參數讀取或寫入 NVS 失敗，部分參數可能是預設值 |
| 11 | `0x00000800` | `ERR_CALIB_TIMEOUT` | 校正程序逾時。維持到下次開機。 |
| 12–31 | | reserved | |

`ERR_TOF` 與 `ERR_THERMAL` 屬於感測器異常（P0）。其他位元對應的告知方式由仲裁器的設計決定，不在本文件範圍內。

### 7.7 串流旗標 `stream_flags`（位元遮罩）

| 位元 | 遮罩 | 名稱 | 為 1 時感測端發送 |
| ---: | --- | --- | --- |
| 0 | `0x01` | `STREAM_TOF` | TOF_FRAME |
| 1 | `0x02` | `STREAM_THERMAL` | THERMAL_FRAME |
| 2 | `0x04` | `STREAM_IMU` | IMU_BATCH |
| 3 | `0x08` | `STREAM_LOG` | LOG |
| 4–7 | | reserved | |

開機時為 0。連線狀態變成 STANDALONE 時感測端必須把它清為 0，手機每次連線後必須重新送出 STREAM_CTRL。STATUS、EVENT、PARAM_VALUE 不受這個旗標控制。

### 7.8 危險物類別 `hazard_class`

| 值 | 名稱 | 涵蓋 |
| ---: | --- | --- |
| 0 | `HAZ_NONE` | 沒有危險物。只用於 EVENT 的欄位，不會出現在 VISION_RESULT 的偵測項目中。 |
| 1 | `HAZ_BLADE` | 刀、美工刀、刀片、剪刀刀刃 |
| 2 | `HAZ_POINT` | 針、圖釘、釘子、螺絲起子尖端、筆尖 |
| 3 | `HAZ_SHARD` | 碎玻璃、金屬碎片、罐頭蓋緣 |
| 4 | `HAZ_SCISSORS` | 剪刀 |

數值就是模型輸出的類別索引加 1。訓練時類別的順序必須是 blade、point、shard、scissors。

### 7.9 畫面座標

相機影像、VISION_RESULT 的框、THERMAL_FRAME 與 TOF_FRAME 使用同一種座標定義：

- 想像站在感測頭的後方，順著感測器的視線往前看，看到的景象就是「畫面」。
- x 軸向右，y 軸向下，原點在畫面的**左上角**。
- 陣列一律以**列優先（row-major）**排列：`index = row × 寬 + col`，`row` 由上往下數，`col` 由左往右數，都從 0 開始。**index 0 是畫面的左上角**。

「畫面的上方」對應到手的哪一個方向，以及每個感測器的原始輸出需要哪些翻轉或旋轉才會符合這個定義，取決於頭板的安裝方式，**必須在硬體上確認**【待驗證】。確認之後由感測端韌體（ToF、熱像）與 XIAO（相機）負責轉正，協定與 App 都不需要修改。三個感測器的視場角不同，所以相同的 `row`／`col` 比例不代表相同的實際方向；座標對齊不在本文件範圍內，做法見 `tools/pc_vision/fusion` 與 App 的 `fusion`。

### 7.10 警示種類 `alert_kind`

| 值 | 名稱 | 說明 |
| ---: | --- | --- |
| 1 | `ALERT_SHARP` | 尖銳物（視覺結果加上距離） |
| 2 | `ALERT_HOT_WARN` | 高溫預警（預設 > 50 ℃） |
| 3 | `ALERT_HOT_STRONG` | 高溫強預警（預設 > 60 ℃） |
| 4 | `ALERT_COLD` | 低溫提示（預設 < 5 ℃） |
| 5 | `ALERT_DISTANCE` | 低電量階段二、三所保留的距離警示 |

### 7.11 事件編號 `event_id`

各事件如何使用 EVENT 的欄位，見第 8.5 節。

| 值 | 名稱 | 說明 |
| ---: | --- | --- |
| `0x01` | `EVT_ALERT_ON` | 警示觸發 |
| `0x02` | `EVT_ALERT_OFF` | 警示解除 |
| `0x03` | `EVT_MODE_CHANGED` | 資訊模式切換 |
| `0x04` | `EVT_GESTURE` | 辨識到手勢 |
| `0x05` | `EVT_DEGRADED` | 降級（連線、電量、感測器、視覺結果） |
| `0x06` | `EVT_RECOVERED` | 從降級恢復 |
| `0x07` | `EVT_LIFECYCLE_CHANGED` | 生命週期狀態改變 |
| `0x08` | `EVT_XIAO_RESET` | 感測端強制重啟 XIAO |
| `0x09` | `EVT_UNKNOWN_OBJECT` | 呈現了「未知物體」標記 |
| `0x0A` | `EVT_HAPTIC_TEST` | 對 HAPTIC_TEST 的回覆 |

降級種類 `degrade_kind`（用於 `EVT_DEGRADED` 與 `EVT_RECOVERED`）：

| 值 | 名稱 | 說明 |
| ---: | --- | --- |
| 1 | `DEG_LINK` | 連線狀態 CONNECTED ↔ STANDALONE |
| 2 | `DEG_BATTERY` | 電量階段改變 |
| 3 | `DEG_SENSOR` | 感測器或周邊的錯誤旗標改變 |
| 4 | `DEG_VISION_STALE` | 視覺結果過期或恢復 |

模式切換來源 `mode_source`：0 = 手勢，1 = 指尖電極，2 = 手機的 MODE_SET。

手勢編號 `gesture_id`：1 = `GESTURE_MODE_TOGGLE`（切換資訊模式的手勢）。手勢集尚未定義，其他數值待補。

### 7.12 震動樣式編號 `pattern_id`

這裡只定義編號。**每個樣式實際的波形（哪幾顆馬達、強度、節奏）由震動語彙預實驗的結果決定**，定案後記錄在感測端的 `core/vocab`，不屬於通訊協定。

| 值 | 名稱 | 用途 | 優先權 |
| ---: | --- | --- | --- |
| `0x00` | `PAT_NONE` | 沒有輸出 | — |
| `0x01` | `PAT_NAV` | 輔助抓取的連續回饋（距離與方位） | P3 |
| `0x02` | `PAT_TEMP` | 溫度模式的連續回饋 | P3 |
| `0x10` | `PAT_MODE_CONFIRM` | 模式切換確認 | P2 |
| `0x11` | `PAT_LINK_DEGRADED` | 連線降級（視覺辨識目前不可用） | P2 |
| `0x12` | `PAT_UNKNOWN_OBJECT` | 未知物體標記 | P2 |
| `0x13` | `PAT_BATT_STAGE` | 低電量階段轉換 | P2 |
| `0x14` | `PAT_SHUTDOWN_IMMINENT` | 即將關機 | 未指定 |
| `0x20` | `PAT_DANGER` | 危險警示（尖銳物或極端溫度） | P1 |
| `0x21` | `PAT_ALERT_CLEARED` | 警示解除 | 未指定 |
| `0x30` | `PAT_SYSTEM_FAULT` | 系統異常告知 | P0 |
| `0x80` | `PAT_TEST_CONST` | 測試用：持續震動 `duration_ms`（S1，500 ms） | 只用於 HAPTIC_TEST |
| `0x81` | `PAT_TEST_DOUBLE` | 測試用：開 U、關 U、開 U（S2）。忽略 `duration_ms`。 | 只用於 HAPTIC_TEST |
| `0x82` | `PAT_TEST_PULSE` | 測試用：開 U、關 U，重複到 `duration_ms` 為止（S3） | 只用於 HAPTIC_TEST |
| `0x83` | `PAT_TEST_ACCEL` | 測試用：每個脈衝開 U，脈衝之間的間隔由 4U 逐漸縮短到 U，到 `duration_ms` 為止（S4）。間隔縮短的確切時間表待預實驗設計時決定。 | 只用於 HAPTIC_TEST |

U 是 HAPTIC_TEST 的時間單位（第 8.12 節），預設 150 ms。`0x01`–`0x7F` 保留給語彙樣式，`0x80`–`0xFF` 保留給測試樣式。

`active_prio` 的值：0–3 分別代表 P0–P3，`0xFF` 代表目前沒有輸出。

### 7.13 參數結果碼 `result`

| 值 | 名稱 | 說明 |
| ---: | --- | --- |
| 0 | `RES_OK` | 成功，`value` 是目前的值 |
| 1 | `RES_CLAMPED` | 要求的值超出範圍，已限制在範圍內；`value` 是實際採用的值 |
| 2 | `RES_UNKNOWN_ID` | 沒有這個參數；`value` 為 0 |
| 3 | `RES_READ_ONLY` | 這個參數不能寫入；`value` 是目前的值 |
| 4 | `RES_REJECTED` | 違反限制條件或目前狀態不允許；`value` 是沒有改變的目前值 |

### 7.14 XIAO 旗標 `flags`（`0x41`，位元遮罩）

| 位元 | 遮罩 | 名稱 | 為 1 的意義 |
| ---: | --- | --- | --- |
| 0 | `0x01` | `XF_PHONE_CTRL` | WebSocket 81 有用戶端連線。這就是「手機是否連線」的定義。 |
| 1 | `0x02` | `XF_PHONE_VIDEO` | WebSocket 82 有用戶端連線 |
| 2 | `0x04` | `XF_CAM_OK` | 相機初始化成功，而且最近 1 s 內取得過影像 |
| 3 | `0x08` | `XF_SENSOR_ALIVE` | 最近 2000 ms 內收到過感測端的 `0x40`。為 0 就是「感測端無回應」。 |
| 4 | `0x10` | `XF_PROTO_MISMATCH` | 最近收到的 `0x40` 的協定版本與 XIAO 不同 |
| 5–7 | | reserved | |

### 7.15 其他

相機解析度 `cam_resolution`：0 = QVGA（320 × 240），1 = VGA（640 × 480，預設），2 = SVGA（800 × 600）。

LOG 等級 `level`：0 = DEBUG，1 = INFO，2 = WARN，3 = ERROR。

馬達編號：位元 i 或陣列索引 i（i = 0–5）對應 ERM(i+1)，也就是 GPIO 4、5、6、7、15、16。各顆馬達在手上的位置由預實驗的參數 P1 決定。

### 7.16 硬體測試的項目與結果

`item`（TEST_RUN 與 TEST_RESULT 共用）。「參數」是 TEST_RUN 用得到的欄位，沒列出的填 0：

| 值 | 名稱 | 測什麼 | 參數 |
| --- | --- | --- | --- |
| `0x00` | `TI_STOP` | 停止所有測試 | |
| `0x01` | `TI_ALL` | 依序做 `0x02`–`0x09`，每項各回一則結果，最後回一則 `TI_ALL`，`value` 是異常的項數 | |
| `0x02` | `TI_I2C0` | 感測頭匯流排：掃描熱像 `0x33` 與 ToF `0x29` | |
| `0x03` | `TI_I2C1` | 手背匯流排：量 SDA、SCL，找電量計 `0x36` 與 OLED `0x3C`，並檢查兩條線是否接反 | |
| `0x04` | `TI_THERMAL` | 熱像 1 秒內的幀數、錯誤數、異常像素與溫度；`value` 是幀數 | |
| `0x05` | `TI_TOF` | ToF 1 秒內的幀數、錯誤數、最近距離；`value` 是幀數 | |
| `0x06` | `TI_BATTERY` | 電量計；`value` 是電壓（mV） | |
| `0x07` | `TI_OLED` | OLED 顯示測試畫面 5 秒 | |
| `0x08` | `TI_XIAO` | 感測端與 XIAO 之間的 UART，兩個方向 | |
| `0x09` | `TI_CAMERA` | XIAO 回報的相機狀態；`value` 是幀率 | |
| `0x10` | `TI_MOTOR` | 震一下 | `arg` 馬達 1–6，0 = 全部；`value` 強度，0 = 255；`ms` 時間，0 = 500，範圍 50–5000 |
| `0x11` | `TI_MOTOR_SEQ` | ERM1 到 ERM6 依序各震 500 ms，間隔 1 秒 | `value` 強度，0 = 255 |
| `0x12` | `TI_MOTOR_RAMP` | 找最小啟動強度：從 40 開始每 600 ms 加 10，到 `duty_cap` 為止 | `arg` 馬達 1–6 |
| `0x13` | `TI_BUZZER` | 蜂鳴器響一聲 | `ms` 時間，小於 10 = 200，最長 2000 |
| `0x14` | `TI_LED` | DevKit 板載燈亮 5 秒 | `arg`：1 紅、2 綠、3 藍、0 恢復 |
| `0x20` | `TI_WIRES` | 線路監看：每 1 ms 量一次感測頭的 SDA、SCL，搖線時找接觸不良 | `ms` 時間，0 = 60000，最短 5000 |

`verdict`：

| 值 | 名稱 | 意義 |
| ---: | --- | --- |
| 0 | `TV_RUNNING` | 還在做，這是目前的進度 |
| 1 | `TV_PASS` | 正常 |
| 2 | `TV_FAIL` | 異常，`text` 說明原因 |
| 3 | `TV_CHECK` | 做完了，要由人確認（感覺、聽或看） |
| 4 | `TV_STOPPED` | 中途停止，`text` 說明原因 |
| 5 | `TV_REJECTED` | 沒有執行，`text` 說明原因 |

---

## 8. 訊息定義

下表由 `gen_vectors.py` 產生，列出每個範例檔的實際長度。長度會變動的訊息（IMU_BATCH、LOG、VISION_RESULT）顯示的是範例的長度。

<!-- GEN:BEGIN lengths -->
| type | 訊息 | payload (bytes) | UART 封包 (bytes) | 範例檔 |
| --- | --- | ---: | ---: | --- |
| `0x01` | STATUS | 28 | 36 | `01_status.uart.bin` |
| `0x02` | TOF_FRAME | 128 | 136 | `02_tof_frame.uart.bin` |
| `0x03` | THERMAL_FRAME | 1536 | 1544 | `03_thermal_frame.uart.bin` |
| `0x04` | IMU_BATCH | 166 | 174 | `04_imu_batch.uart.bin` |
| `0x05` | EVENT | 16 | 24 | `05_event.uart.bin` |
| `0x06` | PARAM_VALUE | 8 | 16 | `06_param_value.uart.bin` |
| `0x07` | LOG | 12 | 20 | `07_log.uart.bin` |
| `0x08` | TEST_RESULT | 17 | 25 | `08_test_result.uart.bin` |
| `0x20` | VISION_RESULT（n = 2） | 21 | 29 | `20_vision_result.uart.bin` |
| `0x20` | VISION_RESULT（n = 0） | 9 | 17 | `20_vision_result_empty.uart.bin` |
| `0x21` | PARAM_SET | 8 | 16 | `21_param_set.uart.bin` |
| `0x22` | PARAM_GET | 1 | 9 | `22_param_get.uart.bin` |
| `0x23` | MODE_SET | 1 | 9 | `23_mode_set.uart.bin` |
| `0x24` | HAPTIC_TEST | 12 | 20 | `24_haptic_test.uart.bin` |
| `0x25` | STREAM_CTRL | 1 | 9 | `25_stream_ctrl.uart.bin` |
| `0x26` | TEST_RUN | 6 | 14 | `26_test_run.uart.bin` |
| `0x40` | HEARTBEAT（感測端 → XIAO） | 4 | 12 | `40_heartbeat_sensor.uart.bin` |
| `0x41` | HEARTBEAT（XIAO → 感測端與手機） | 18 | 26 | `41_heartbeat_xiao.uart.bin` |
| `0x42` | CAM_CONFIG | 4 | 12 | `42_cam_config.uart.bin` |
<!-- GEN:END lengths -->

訊息總表：

| `type` | 名稱 | 方向 | 頻率 | 確認方式 | 是否保存 |
| --- | --- | --- | --- | --- | --- |
| `0x01` | STATUS | 感測端 → 手機 | 5 Hz | 無（週期性） | 否 |
| `0x02` | TOF_FRAME | 感測端 → 手機 | 15 Hz（`STREAM_TOF`） | 無（週期性） | 否 |
| `0x03` | THERMAL_FRAME | 感測端 → 手機 | 4 Hz（`STREAM_THERMAL`） | 無（週期性） | 否 |
| `0x04` | IMU_BATCH | 感測端 → 手機 | 8 Hz（`STREAM_IMU`） | 無；以 `first_index` 偵測缺漏 | 否 |
| `0x05` | EVENT | 感測端 → 手機 | 事件發生時 | 無；以 `seq` 偵測缺漏 | 否 |
| `0x06` | PARAM_VALUE | 感測端 → 手機 | 回覆時 | 它本身就是確認 | 否 |
| `0x07` | LOG | 感測端 → 手機 | 除錯時（`STREAM_LOG`） | 無 | 否 |
| `0x08` | TEST_RESULT | 感測端 → 手機 | 硬體測試時 | 它本身就是確認 | 否 |
| `0x20` | VISION_RESULT | 手機 → 感測端 | 每幀推論後，約 10 Hz | 無（週期性） | 否 |
| `0x21` | PARAM_SET | 手機 → 感測端 | 使用者操作時 | PARAM_VALUE，逾時重送 | 參數值存入感測端 NVS |
| `0x22` | PARAM_GET | 手機 → 感測端 | 連線後 | PARAM_VALUE，逾時重送 | 否 |
| `0x23` | MODE_SET | 手機 → 感測端 | 使用者操作時 | 觀察 STATUS，逾時重送 | 否 |
| `0x24` | HAPTIC_TEST | 手機 → 感測端 | 預實驗時 | `EVT_HAPTIC_TEST`，不自動重送 | 否 |
| `0x25` | STREAM_CTRL | 手機 → 感測端 | 切換畫面時 | 觀察 STATUS，逾時重送 | 否 |
| `0x26` | TEST_RUN | 手機 → 感測端 | 硬體測試時 | TEST_RESULT，不自動重送 | 否 |
| `0x40` | HEARTBEAT | 感測端 → XIAO | 5 Hz | 無（週期性） | 否 |
| `0x41` | HEARTBEAT | XIAO → 感測端、手機 | 5 Hz | 無（週期性） | 否 |
| `0x42` | CAM_CONFIG | 手機 → XIAO | 使用者操作時 | 觀察 `0x41`，逾時重送 | 否 |

### 8.1 `0x01` STATUS

- **發送者**：感測端。**接收者**：手機（經 XIAO 轉送）。
- **頻率**：5 Hz（每 200 ms 一次）。只要 XIAO 已上電就必須發送，不受 `stream_flags` 與連線狀態影響。
- **payload 長度**：28 bytes。
- **確認**：無。**保存**：否。

| 位移 | 型別 | 欄位 | 單位／比例 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- | --- |
| 0 | `uint8_t` | `proto_ver` | — | 1 | 協定版本（第 2 節） |
| 1 | `uint8_t` | `lifecycle` | 列舉 7.1 | 0–6 | 生命週期狀態 |
| 2 | `uint8_t` | `info_mode` | 位元 7.2 | 0–7 | 目前開啟的功能 |
| 3 | `uint8_t` | `conn_state` | 列舉 7.3 | 0–1 | 連線狀態 |
| 4 | `uint8_t` | `batt_stage` | 列舉 7.4 | 0–4 | 電量階段 |
| 5 | `uint8_t` | `batt_pct` | % | 0–100；255 = 未知 | 電量 |
| 6 | `uint16_t` | `batt_mv` | mV | 2500–4500；0 = 未知 | 電池電壓 |
| 8 | `uint8_t` | `power_flags` | 位元 7.5 | | 充電中、USB 電源、XIAO 電源 |
| 9 | `uint8_t` | `pattern_id` | 列舉 7.12 | | 仲裁器目前輸出的震動樣式；沒有輸出時為 `PAT_NONE`。在 TEST 狀態下是正在播放的測試樣式。 |
| 10 | `uint8_t` | `active_prio` | — | 0–3；255 = 無 | 目前輸出的樣式所屬的優先權 |
| 11 | `uint8_t` | `stream_flags` | 位元 7.7 | | 目前生效的串流旗標 |
| 12 | `uint32_t` | `error_flags` | 位元 7.6 | | 錯誤旗標 |
| 16 | `uint32_t` | `uptime_ms` | ms | | 感測端開機後經過的時間。EVENT 與 IMU_BATCH 的時間戳使用同一個時鐘。 |
| 20 | `uint16_t` | `uart_crc_err` | 次 | 回繞 | 感測端開機以來 CRC 不符的候選封包數（第 5.7 節步驟 8） |
| 22 | `uint16_t` | `uart_seq_lost` | 個 | 回繞 | 感測端開機以來依 `seq` 統計的掉包數（第 6.2 節） |
| 24 | `uint8_t` | `duty_cap` | PWM duty | 0–255 | 目前的馬達 duty 上限，等於 `min(255, floor(255 × 3000 ÷ batt_mv))`；電壓未知或已接上 USB 電源時為 173（以 4400 mV 計算，因為 VSYS 可能到 4.4 V） |
| 25 | `uint8_t` | `fw_major` | — | | 感測端韌體版本，主版號 |
| 26 | `uint8_t` | `fw_minor` | — | | 次版號 |
| 27 | `uint8_t` | `fw_patch` | — | | 修訂號 |

### 8.2 `0x02` TOF_FRAME

- **發送者**：感測端。**接收者**：手機。
- **頻率**：15 Hz（每取得一幀新的 ToF 資料送一次），只有 `STREAM_TOF` 為 1 時發送。
- **payload 長度**：128 bytes。
- **確認**：無。**保存**：否。

| 位移 | 型別 | 欄位 | 單位／比例 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- | --- |
| 0 | `uint16_t[64]` | `dist_mm` | mm | 1–4000；**0 = 無效** | 8 × 8 個區塊的距離 |

區塊順序依第 7.9 節：`index = row × 8 + col`，index 0 是畫面左上角，index 7 是右上角，index 63 是右下角。區塊沒有目標或量測不可信時填 0，接收端不得把 0 當成「距離為零」。方向與手的對應關係待硬體確認【待驗證】。

### 8.3 `0x03` THERMAL_FRAME

- **發送者**：感測端。**接收者**：手機。
- **頻率**：4 Hz（MLX90640 以 8 Hz 輸出子頁，兩個子頁組成一幀），只有 `STREAM_THERMAL` 為 1 時發送。
- **payload 長度**：1536 bytes。
- **確認**：無。**保存**：否。

| 位移 | 型別 | 欄位 | 單位／比例 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- | --- |
| 0 | `int16_t[768]` | `temp_c100` | ℃ × 100 | −4000 至 30000；**−32768 = 無效** | 32 × 24 個像素的溫度 |

像素順序依第 7.9 節：`index = row × 32 + col`，共 24 列、每列 32 個，index 0 是畫面左上角，index 31 是右上角，index 767 是右下角。溫度 = `temp_c100 ÷ 100`，例如 6234 代表 62.34 ℃，−550 代表 −5.50 ℃。方向與手的對應關係待硬體確認【待驗證】。

數值格式（`int16_t` 小端序、℃ × 100）與既有的 `thermal_haptics` 韌體相同，但有兩點不同：既有格式在 768 個像素後面還有 14 個附加欄位，本訊息沒有；既有格式送的是感測器的原始順序並另外用 `MIRROR_VIEW` 欄位告知，本訊息由韌體先轉成第 7.9 節的畫面座標。

### 8.4 `0x04` IMU_BATCH

- **發送者**：感測端。**接收者**：手機。
- **頻率**：取樣率 104 Hz，每累積 13 筆送一次，所以是 8 Hz。只有 `STREAM_IMU` 為 1 時發送（錄製資料時）。
- **payload 長度**：10 + 12 × n bytes，n 為 1–32。n = 13 時是 166 bytes。
- **確認**：無。**保存**：否。

| 位移 | 型別 | 欄位 | 單位／比例 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- | --- |
| 0 | `uint32_t` | `t_first_ms` | ms | | 第一筆取樣的時間（感測端的 `uptime_ms` 時鐘） |
| 4 | `uint16_t` | `first_index` | 筆 | 回繞 | 第一筆取樣的流水號。`STREAM_IMU` 由 0 變 1 時歸零，之後每筆加 1，65535 之後回到 0。 |
| 6 | `uint8_t` | `n` | 筆 | 1–32 | 這一批的取樣數 |
| 7 | `uint8_t` | `odr_hz` | Hz | 104 | 取樣率 |
| 8 | `uint8_t` | `accel_fs_g` | g | 2、4、8、16 | 加速度計的滿刻度。1 LSB = `accel_fs_g ÷ 32768` g（±4 g 時為 0.122 mg）。 |
| 9 | `uint8_t` | `gyro_fs_125dps` | 125 dps | 1、2、4、8、16 | 陀螺儀的滿刻度除以 125 dps。1 LSB = `4.375 × gyro_fs_125dps` mdps（±2000 dps 時為 70 mdps）。 |
| 10 + 12k | `int16_t[6]` | `sample[k]` | LSB | | 第 k 筆取樣（k = 0 … n−1），依序為 `ax`、`ay`、`az`、`gx`、`gy`、`gz` |

取樣值是 LSM6DSOX 的原始讀數，軸向是晶片本身的 X、Y、Z。晶片的軸向與手的對應關係待硬體確認【待驗證】。預設的滿刻度是 ±4 g 與 ±2000 dps【建議】，實際值以訊息中的欄位為準。

手機把相鄰兩批的 `first_index` 相減，就能知道中間少了幾筆：下一批的 `first_index` 應等於上一批的 `first_index + n`（以 65536 取餘數）。

### 8.5 `0x05` EVENT

- **發送者**：感測端。**接收者**：手機。
- **頻率**：事件發生時送一次。不受 `stream_flags` 控制。
- **payload 長度**：16 bytes。
- **確認**：無。**保存**：否。

EVENT 只送一次而且不重傳，所以可能遺失。手機可以從 `seq` 的缺口知道掉了訊息，並從下一個 STATUS 得到目前的狀態。EVENT 的用途是實驗紀錄與延遲量測；App 的畫面狀態必須以 STATUS 為準，不得只依賴 EVENT。

| 位移 | 型別 | 欄位 | 意義 |
| ---: | --- | --- | --- |
| 0 | `uint32_t` | `t_ms` | 事件發生的時間（感測端的 `uptime_ms` 時鐘） |
| 4 | `uint8_t` | `event_id` | 事件編號（列舉 7.11） |
| 5 | `uint8_t` | `a` | 依事件而定，見下表 |
| 6 | `uint8_t` | `b` | 依事件而定 |
| 7 | `uint8_t` | `c` | 依事件而定 |
| 8 | `int16_t` | `v1` | 依事件而定 |
| 10 | `uint16_t` | `v2` | 依事件而定 |
| 12 | `uint32_t` | `v3` | 依事件而定 |

各事件的欄位用法如下，沒有列出的欄位填 0：

| 事件 | `a` | `b` | `c` | `v1` | `v2` | `v3` |
| --- | --- | --- | --- | --- | --- | --- |
| `EVT_ALERT_ON` | `alert_kind` | `hazard_class`（只有尖銳物） | 呈現的 `pattern_id` | 溫度，℃ × 100（只有溫度類警示） | 最近距離，mm；0 = 未知 | 觸發警示的 `frame_id`（只有尖銳物） |
| `EVT_ALERT_OFF` | `alert_kind` | `hazard_class` | 呈現的 `pattern_id` | 解除時的溫度，℃ × 100 | 解除時的最近距離，mm | 這次警示持續的時間，ms |
| `EVT_MODE_CHANGED` | 新的 `info_mode` | 舊的 `info_mode` | `mode_source` | | | |
| `EVT_GESTURE` | `gesture_id` | 信心值 0–255（規則判斷時為 255） | | | | |
| `EVT_DEGRADED` | `degrade_kind` | 新的值（見下） | 舊的值 | | | 當時的 `error_flags` |
| `EVT_RECOVERED` | `degrade_kind` | 新的值 | 舊的值 | | | 當時的 `error_flags` |
| `EVT_LIFECYCLE_CHANGED` | 新的 `lifecycle` | 舊的 `lifecycle` | | | | |
| `EVT_XIAO_RESET` | 第幾次嘗試（1–3） | 1 = 這是最後一次，之後停止重試 | | | | |
| `EVT_UNKNOWN_OBJECT` | | | 呈現的 `pattern_id` | | 最近距離，mm | |
| `EVT_HAPTIC_TEST` | 結果：0 = 已開始，1 = 不在 TEST 狀態，2 = 不支援的樣式，3 = 引數無效 | 實際驅動的馬達遮罩 | 當時的 `duty_cap` | | 實際的持續時間，ms | HAPTIC_TEST 的 `tag` |

`EVT_DEGRADED` 與 `EVT_RECOVERED` 的「新的值／舊的值」：`DEG_LINK` 時是 `conn_state`；`DEG_BATTERY` 時是 `batt_stage`；`DEG_SENSOR` 與 `DEG_VISION_STALE` 時填 0，改看 `v3`。

### 8.6 `0x06` PARAM_VALUE

- **發送者**：感測端。**接收者**：手機。
- **頻率**：每收到一個 PARAM_SET 或 PARAM_GET 就回覆（第 9.3 節）。
- **payload 長度**：8 bytes。
- **確認**：它本身就是 PARAM_SET 與 PARAM_GET 的確認。**保存**：否。

| 位移 | 型別 | 欄位 | 單位／比例 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- | --- |
| 0 | `uint8_t` | `param_id` | 第 9.1 節 | | 參數編號 |
| 1 | `uint8_t` | `result` | 列舉 7.13 | 0–4 | 結果碼 |
| 2 | `uint16_t` | `reserved` | — | 0 | |
| 4 | `int32_t` | `value` | 依參數 | 依參數 | 參數目前的值。所有參數在線上都以 `int32_t` 傳送，不論它在第 9.1 節的邏輯型別是什麼。 |

### 8.7 `0x07` LOG

- **發送者**：感測端。**接收者**：手機。
- **頻率**：除錯時，只有 `STREAM_LOG` 為 1 時發送。感測端每秒不得送出超過 10 則。
- **payload 長度**：1 + L bytes，L 是文字的位元組數，0–127。
- **確認**：無。**保存**：否。

| 位移 | 型別 | 欄位 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- |
| 0 | `uint8_t` | `level` | 0–3 | 等級：0 = DEBUG，1 = INFO，2 = WARN，3 = ERROR |
| 1 | `uint8_t[L]` | `text` | UTF-8 | 文字，佔滿 payload 剩下的部分。沒有結尾的 NUL，也不需要換行字元。 |

### 8.8 `0x20` VISION_RESULT

- **發送者**：手機。**接收者**：感測端（經 XIAO 轉送）。
- **頻率**：每完成一幀推論就送一次，約 10 Hz。**沒有偵測到任何東西時也必須送出，此時 n = 0**（第 10.2 節）。手機沒有收到影像時不送。畫面太暗或鏡頭被蓋住、無法判斷時也不送，讓感測端依 T1 把視覺結果視為過期，不能用 n = 0 表示「看不清楚」。
- **payload 長度**：9 + 6 × n bytes，n 為 0–3，所以是 9、15、21 或 27 bytes。
- **確認**：無。**保存**：否。

| 位移 | 型別 | 欄位 | 單位／比例 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- | --- |
| 0 | `uint16_t` | `frame_id` | — | 0–65535 | 這次推論所用影像的 `frame_id`（原樣抄自 WebSocket 82） |
| 2 | `uint16_t` | `infer_ms` | ms | 0–65535，超過時填 65535 | 手機的處理時間：從收完該則 WebSocket 82 訊息，到把這則 VISION_RESULT 交給 WebSocket 81 為止（包含解碼、前處理、推論、後處理） |
| 4 | `uint32_t` | `capture_ms` | ms | | 該影像的 `capture_ms`（原樣抄自 WebSocket 82，是 XIAO 的時鐘） |
| 8 | `uint8_t` | `n` | 筆 | 0–3 | 偵測數 |
| 9 + 6k | `uint8_t` | `det[k].class` | 列舉 7.8 | 1–4 | 類別 |
| 10 + 6k | `uint8_t` | `det[k].conf` | 1/255 | 0–255 | 信心值，實際值 = `conf ÷ 255` |
| 11 + 6k | `uint8_t` | `det[k].cx` | 影像寬的 1/255 | 0–255 | 框中心的 x：0 是影像左緣，255 是右緣 |
| 12 + 6k | `uint8_t` | `det[k].cy` | 影像高的 1/255 | 0–255 | 框中心的 y：0 是影像上緣，255 是下緣 |
| 13 + 6k | `uint8_t` | `det[k].w` | 影像寬的 1/255 | 0–255 | 框的寬度 |
| 14 + 6k | `uint8_t` | `det[k].h` | 影像高的 1/255 | 0–255 | 框的高度 |

- 座標相對於收到的 JPEG（第 7.9 節的畫面座標），不是相對於模型的輸入尺寸。
- 偵測項目必須依信心值由高到低排列；超過 3 筆時只送信心值最高的 3 筆。
- **警示用的信心值閾值由感測端套用**（參數 `VISION_CONF_MIN`）。手機只做 NMS 與一個固定的低門檻過濾（建議 `conf ≥ 64`，約 0.25），不得自行套用 `VISION_CONF_MIN`。
- 感測端忽略 `class` 為 0 或不認得的項目。
- 感測端以收到這則訊息的時間計算「視覺結果的年齡」。`capture_ms` 與 `infer_ms` 用於延遲量測（第 8.15 節）。

### 8.9 `0x21` PARAM_SET

- **發送者**：手機。**接收者**：感測端。
- **頻率**：使用者操作時。手機每秒不得送出超過 10 則。
- **payload 長度**：8 bytes。
- **確認**：感測端以 PARAM_VALUE 回覆；沒有收到就重送（第 9.3 節）。**保存**：第 9.1 節標示為「是」的參數存入感測端的 NVS。

| 位移 | 型別 | 欄位 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- |
| 0 | `uint8_t` | `param_id` | 第 9.1 節 | 參數編號。不得使用 `0xFF`。 |
| 1 | `uint8_t` | `reserved0` | 0 | |
| 2 | `uint16_t` | `reserved1` | 0 | |
| 4 | `int32_t` | `value` | 依參數 | 要設定的值（絕對值，不是增量） |

### 8.10 `0x22` PARAM_GET

- **發送者**：手機。**接收者**：感測端。
- **頻率**：連線後一次，之後視需要。
- **payload 長度**：1 byte。
- **確認**：感測端以 PARAM_VALUE 回覆。**保存**：否。

| 位移 | 型別 | 欄位 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- |
| 0 | `uint8_t` | `param_id` | 第 9.1 節，或 `0xFF` | 要讀取的參數；`0xFF` 表示全部 |

### 8.11 `0x23` MODE_SET

- **發送者**：手機。**接收者**：感測端。
- **頻率**：使用者操作時。
- **payload 長度**：1 byte。
- **確認**：手機觀察 STATUS 的 `info_mode`（第 10.3 節）。**保存**：否。

| 位移 | 型別 | 欄位 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- |
| 0 | `uint8_t` | `info_mode` | 0–7 | 要生效的功能開關（位元 7.2）。這是完整的新值，不是要切換的位元。 |

感測端在 INIT 與 TEST 狀態下忽略，其他狀態都接受。在 READY 狀態下收到時進入 RUNNING。模式確實改變時，感測端送出 `EVT_MODE_CHANGED`（`mode_source` = 2）；要求的模式與目前相同時不送事件。

### 8.12 `0x24` HAPTIC_TEST

- **發送者**：手機。**接收者**：感測端。
- **頻率**：預實驗時，每個試次一則。
- **payload 長度**：12 bytes。
- **確認**：感測端以 `EVT_HAPTIC_TEST` 回覆。手機不得自動重送（見下）。**保存**：否。

| 位移 | 型別 | 欄位 | 單位／比例 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- | --- |
| 0 | `uint16_t` | `tag` | — | 0–65535 | 試次標籤，由手機自訂。感測端在 `EVT_HAPTIC_TEST` 的 `v3` 原樣送回。 |
| 2 | `uint8_t` | `pattern_id` | 列舉 7.12 | `0x80`–`0x83` | 測試樣式。版本 1 只接受測試樣式；語彙樣式待震動語彙定案後再定義。 |
| 3 | `uint8_t` | `unit_10ms` | 10 ms | 5–100；0 = 預設 150 ms | 節奏的時間單位 U |
| 4 | `uint16_t` | `duration_ms` | ms | 1–10000；**0 = 立刻停止** | 持續時間。超過 10000 時以 10000 計。 |
| 6 | `uint8_t[6]` | `duty` | PWM duty | 0–255 | 六顆馬達各自的 duty，`duty[i]` 對應 ERM(i+1)；0 表示該顆不動作 |

- 感測端**只在生命週期為 TEST 時接受**。其他狀態下不驅動馬達，並回覆結果 1。
- `pattern_id` 不在 `0x80`–`0x83` 時不驅動馬達，並回覆結果 2。`unit_10ms` 超出範圍時限制在範圍內。`duration_ms` 為 0 或六個 `duty` 全部為 0 時，停止目前的測試輸出。
- 每顆馬達實際輸出的 duty 是 `min(duty[i], duty_cap)`。`duty_cap` 是保護馬達的硬體上限，一律套用；使用者參數 `MOTOR_ENABLE_MASK` 與 `MOTOR_MAX_DUTY` 在 TEST 狀態下不套用。
- 多顆馬達同時啟動時，感測端照正常運作時的做法錯開 5–10 ms。
- 新的 HAPTIC_TEST 會立刻取代正在播放的測試輸出。
- `duty` 是陣列而不是「一個馬達編號加一個 duty」，因為震動測試需要同時驅動多顆馬達：幻覺定位要讓相鄰兩顆馬達以不同強度同時震動，有些樣式要讓三顆同時震動。
- 手機在 300 ms 內沒有收到 `EVT_HAPTIC_TEST` 時，**不得**自動重送，因為無法分辨是指令遺失還是回覆遺失，重送可能讓受試者感受到兩次刺激。App 應把這個試次標示為「未確認」，由實驗人員決定是否重做。

### 8.13 `0x25` STREAM_CTRL

- **發送者**：手機。**接收者**：感測端。
- **頻率**：連線後一次，之後每次切換畫面時。
- **payload 長度**：1 byte。
- **確認**：手機觀察 STATUS 的 `stream_flags`（第 10.3 節）。**保存**：否。

| 位移 | 型別 | 欄位 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- |
| 0 | `uint8_t` | `stream_flags` | `0x00`–`0x0F` | 要生效的串流旗標（位元 7.7）。這是完整的新值，不是要切換的位元。 |

### 8.14 `0x40` HEARTBEAT（感測端 → XIAO）

- **發送者**：感測端。**接收者**：XIAO。不轉送。
- **頻率**：5 Hz（每 200 ms 一次），只要 XIAO 已上電就必須發送。
- **payload 長度**：4 bytes。
- **確認**：無。**保存**：否。

| 位移 | 型別 | 欄位 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- |
| 0 | `uint8_t` | `proto_ver` | 1 | 協定版本 |
| 1 | `uint8_t` | `batt_stage` | 0–4 | 電量階段（列舉 7.4） |
| 2 | `uint8_t` | `batt_pct` | 0–100；255 = 未知 | 電量 |
| 3 | `uint8_t` | `reserved` | 0 | |

### 8.15 `0x41` HEARTBEAT（XIAO → 感測端與手機）

- **發送者**：XIAO。**接收者**：感測端（UART）與手機（WebSocket 81）。兩邊收到的內容與 `seq` 相同。
- **頻率**：5 Hz（每 200 ms 一次）。XIAO 上電後必須在 2 s 內送出第一則【待驗證】，即使 AP 或相機還沒準備好（以 `flags` 反映實際狀態）。
- **payload 長度**：18 bytes。
- **確認**：無。**保存**：否。

| 位移 | 型別 | 欄位 | 單位／比例 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- | --- |
| 0 | `uint8_t` | `proto_ver` | — | 1 | 協定版本 |
| 1 | `uint8_t` | `flags` | 位元 7.14 | | 手機是否連線、相機是否正常、感測端是否有回應、版本是否相符 |
| 2 | `uint8_t` | `fps` | 幀/秒 | 0–255 | 最近 1 s 內實際送到 WebSocket 82 的幀數 |
| 3 | `int8_t` | `rssi_dbm` | dBm | −127 至 −1；0 = 沒有連線的裝置 | XIAO 量到的手機訊號強度 |
| 4 | `uint32_t` | `uptime_ms` | ms | | XIAO 送出這則訊息時的 `millis()`，與 `capture_ms` 是同一個時鐘 |
| 8 | `uint16_t` | `uart_crc_err` | 次 | 回繞 | XIAO 開機以來從 UART 收到的 CRC 不符候選數 |
| 10 | `uint16_t` | `uart_seq_lost` | 個 | 回繞 | XIAO 開機以來依感測端的 `seq` 統計的掉包數 |
| 12 | `uint8_t` | `cam_resolution` | 列舉 7.15 | 0–2 | 目前生效的解析度 |
| 13 | `uint8_t` | `cam_quality` | — | 4–63 | 目前生效的 JPEG 品質 |
| 14 | `uint8_t` | `cam_target_fps` | 幀/秒 | 1–30 | 目前生效的目標幀率 |
| 15 | `uint8_t` | `fw_major` | — | | XIAO 韌體版本，主版號 |
| 16 | `uint8_t` | `fw_minor` | — | | 次版號 |
| 17 | `uint8_t` | `fw_patch` | — | | 修訂號 |

**時鐘換算與延遲量測**：感測端每收到一則 `0x41`，就記下 `offset = 感測端收到的時間 − uptime_ms`。這個差值就是兩個時鐘的差（誤差約為 UART 的傳輸時間，數毫秒）。之後收到 VISION_RESULT 時，`感測端收到的時間 − (capture_ms + offset)` 就是「相機擷取到感測端收到結果」的總延遲，其中手機的處理佔 `infer_ms`，其餘是 WiFi 與 UART 的傳輸時間。各階段延遲就用這個方法量測。

### 8.16 `0x42` CAM_CONFIG

- **發送者**：手機。**接收者**：XIAO。不轉送，**只會出現在 WebSocket 81 上**，不會出現在 UART 上。
- **頻率**：使用者操作時。
- **payload 長度**：4 bytes。
- **確認**：手機觀察 `0x41` 的 `cam_resolution`、`cam_quality`、`cam_target_fps`（第 10.3 節）。**保存**：否；XIAO 每次開機都使用預設值（VGA、品質 12、10 fps）【待驗證】，手機連線後如果需要其他設定必須重新送出。

| 位移 | 型別 | 欄位 | 有效範圍 | 意義 |
| ---: | --- | --- | --- | --- |
| 0 | `uint8_t` | `resolution` | 0–2 | 解析度（列舉 7.15）。不認得的值會讓 XIAO 忽略整則訊息。 |
| 1 | `uint8_t` | `jpeg_quality` | 4–63 | `esp_camera` 的 JPEG 品質，數字越小畫質越好、檔案越大。超出範圍時 XIAO 限制在範圍內。 |
| 2 | `uint8_t` | `target_fps` | 1–30 | 目標幀率。超出範圍時 XIAO 限制在範圍內。 |
| 3 | `uint8_t` | `reserved` | 0 | |

### 8.17 `0x26` TEST_RUN

- **發送者**：手機。**接收者**：感測端。
- **頻率**：使用者在測試頁面操作時。
- **payload 長度**：6 bytes。
- **確認**：感測端以 TEST_RESULT 回覆。手機不得自動重送（理由同 HAPTIC_TEST）。**保存**：否。

| 位移 | 型別 | 欄位 | 意義 |
| ---: | --- | --- | --- |
| 0 | `uint8_t` | `item` | 項目（列舉 7.16） |
| 1 | `uint8_t` | `arg` | 依項目而定 |
| 2 | `uint8_t` | `value` | 依項目而定 |
| 3 | `uint8_t` | `reserved` | 0 |
| 4 | `uint16_t` | `ms` | 時間，依項目而定 |

這是檢查硬體有沒有接好、有沒有壞用的，和受試者的預實驗（HAPTIC_TEST、TEST 狀態）分開，所以**感測器異常時也可以執行**。序列埠指令走同一條路，不需要手機。

- 馬達測試（`0x10`–`0x12`）期間，一般回饋與感測器異常的告知暫停，危險偵測繼續運作。**一出現危險警示就停止測試**，回覆 `TV_STOPPED`，並立刻呈現警示。
- 下列情況回覆 `TV_REJECTED`：還在開機、正在危險警示、電量階段三以上、正在 TEST 狀態。由手機開始的測試在手機斷線時自動停止。
- 實際強度是 `min(要求的強度, duty_cap)`。`MOTOR_ENABLE_MASK`、`MOTOR_MAX_DUTY`、`BUZZER_ENABLE` 不套用，因為要測的是硬體。
- 新的馬達測試會取代進行中的。
- **線路監看（`0x20`）期間感測器停讀，沒有任何危險警示。** 生命週期顯示為 `LC_TEST`，手機**必須**告訴使用者這件事。時間到、收到 `TI_STOP`、或手機斷線時結束，感測器自動恢復，生命週期回到 RUNNING。

### 8.18 `0x08` TEST_RESULT

- **發送者**：感測端。**接收者**：手機。
- **頻率**：收到 TEST_RUN 之後，或由序列埠開始測試時。每秒不得超過 10 則。
- **payload 長度**：4 + L bytes，L 是文字的位元組數，0–180。
- **確認**：無。**保存**：否。

| 位移 | 型別 | 欄位 | 意義 |
| ---: | --- | --- | --- |
| 0 | `uint8_t` | `item` | 項目（列舉 7.16） |
| 1 | `uint8_t` | `verdict` | 結果（列舉 7.16） |
| 2 | `uint16_t` | `value` | 依項目而定，見下 |
| 4 | `uint8_t[L]` | `text` | 給人看的說明，UTF-8，沒有結尾的 NUL |

- `TV_RUNNING` 時的 `value`：馬達測試是 `馬達編號 × 256 + 實際強度`（編號 0 = 全部）；線路監看是 `SCL × 256 + SDA`，每條線 0 = 低電位、1 = 正常、2 = 碰到 3V3、3 = 斷線。
- 單項檢查最慢約 2 秒回覆。線路監看要等感測器停在安全的地方，開機中最久 12 秒才開始。

---

## 9. 參數

### 9.1 參數表

所有參數在 PARAM_SET 與 PARAM_VALUE 中都以 `int32_t` 傳送。「型別」欄是感測端內部儲存用的邏輯型別，同時說明數值的合理範圍。

| 編號 | 名稱 | 型別 | 單位 | 範圍 | 預設值 | 存入 NVS | 說明 |
| --- | --- | --- | --- | --- | ---: | --- | --- |
| `0x01` | `TEMP_HOT_WARN` | `int16_t` | ℃ × 100 | 2500 至 15000 | 5000 | 是 | 高溫預警閾值（50 ℃）。必須小於 `TEMP_HOT_STRONG`。 |
| `0x02` | `TEMP_HOT_STRONG` | `int16_t` | ℃ × 100 | 2500 至 15000 | 6000 | 是 | 高溫強預警閾值（60 ℃）。必須大於 `TEMP_HOT_WARN`。 |
| `0x03` | `TEMP_COLD` | `int16_t` | ℃ × 100 | −2000 至 2000 | 500 | 是 | 低溫提示閾值（5 ℃） |
| `0x04` | `TEMP_HYST` | `uint16_t` | ℃ × 100 | 0 至 1000 | 300 | 是 | 溫度遲滯量（3 ℃） |
| `0x05` | `DIST_ALERT` | `uint16_t` | mm | 50 至 1000 | 150 | 是 | 警戒距離（15 cm） |
| `0x06` | `DIST_HYST` | `uint16_t` | mm | 0 至 200 | 20 | 是 | 距離遲滯量（2 cm） |
| `0x07` | `VISION_CONF_MIN` | `uint8_t` | 1/255 | 0 至 255 | 128 | 是 | 視覺信心值閾值（約 0.50）【待驗證】。偵測的 `conf` 必須大於或等於這個值才用於警示。 |
| `0x08` | `MOTOR_ENABLE_MASK` | `uint8_t` | 位元遮罩 | `0x01` 至 `0x3F` | `0x3F` | 是 | 各馬達的開關，位元 i 對應 ERM(i+1)。位元 6、7 會被清除；結果為 0 時拒絕。4 顆馬達的手套設 `0x3A`：ERM1、ERM3 都關閉時，感測端把原本由它們震的提示改由 ERM4、ERM6 震。 |
| `0x09` | `MOTOR_MAX_DUTY` | `uint8_t` | PWM duty | 64 至 255 | 255 | 是 | 使用者設定的馬達強度上限。實際上限是它與 `duty_cap` 中較小的一個。下限 64 待實驗二量出最低啟動 duty 後修正【待驗證】。 |
| `0x0A` | `BUZZER_ENABLE` | `uint8_t` | 布林 | 0 至 1 | 1 | 是 | 是否使用蜂鳴器 |
| `0x40` | `TEST_MODE` | `uint8_t` | 布林 | 0 至 1 | 0 | 否 | 寫入 1 進入 TEST 狀態，寫入 0 離開（第 9.4 節） |

`0xFF` 不是參數，它在 PARAM_GET 中代表「全部」。`0x01`–`0x3F` 給會保存的設定值，`0x40`–`0x7F` 給不保存的執行期開關，`0x80`–`0xFE` 保留。

協定沒有「恢復預設值」的指令。App 知道這張表，需要時逐一送出預設值即可。

### 9.2 遲滯的定義

`TEMP_HYST` 與 `DIST_HYST`（記為 h）的用法如下。警示在量測值**越過閾值時成立**，在退回閾值內側 h 以上時才解除：

| 警示 | 成立條件 | 解除條件 |
| --- | --- | --- |
| 高溫預警、高溫強預警 | 溫度 ≥ 閾值 | 溫度 ≤ 閾值 − h |
| 低溫提示 | 溫度 ≤ 閾值 | 溫度 ≥ 閾值 + h |
| 警戒距離 | 距離 ≤ 閾值 | 距離 ≥ 閾值 + h |

遲滯採用單邊定義，讓警示恰好在使用者設定的閾值成立，不會因為遲滯而延後。

### 9.3 設定與讀取的流程

```mermaid
sequenceDiagram
    participant P as 手機
    participant S as 感測端
    P->>S: PARAM_SET（param_id, value）
    S->>P: PARAM_VALUE（param_id, result, 實際的 value）
    Note over P: 300 ms 內沒有收到同一個 param_id 的 PARAM_VALUE 就重送，最多共送 5 次
    Note over S: 數值立刻生效，2 s 內寫入 NVS
```

感測端的要求：

1. 每收到一個 PARAM_SET，**必須**在 100 ms 內回覆一個 PARAM_VALUE，內容是處理之後該參數的實際值。重複收到相同的 PARAM_SET 時也必須每次都回覆。
2. 數值超出範圍時，限制在範圍內並回覆 `RES_CLAMPED`。違反限制條件（例如 `TEMP_HOT_WARN` 不小於 `TEMP_HOT_STRONG`、`MOTOR_ENABLE_MASK` 為 0）或目前狀態不允許時，不改變數值並回覆 `RES_REJECTED`。參數編號不存在時回覆 `RES_UNKNOWN_ID`。
3. 新的值立刻生效。需要保存的參數必須在最後一次修改後 2 s 內寫入 NVS；連續修改時可以合併成一次寫入。寫入失敗時設定 `ERR_NVS`，不另外通知。
4. 收到 PARAM_GET 時，回覆該參數的 PARAM_VALUE（`result` 為 `RES_OK` 或 `RES_UNKNOWN_ID`）。`param_id` 為 `0xFF` 時，依參數編號由小到大，為表中每一個參數各送一個 PARAM_VALUE。
5. 生命週期為 INIT 時可以不回覆。

手機的要求：

1. 送出 PARAM_SET 後等待 **300 ms**。沒有收到 `param_id` 相同的 PARAM_VALUE 就重送（重送的訊息使用新的 `seq`），**最多共送 5 次**。5 次都沒有回覆時，向使用者顯示設定失敗，並把畫面恢復成上一次已知的值。
2. PARAM_SET 傳的是絕對值，所以重複送達不會造成問題。
3. 同一個參數同一時間只能有一個等待中的 PARAM_SET。使用者拖動滑桿時，只送最新的值，而且每秒不超過 10 則。
4. 畫面上顯示的數值必須以收到的 PARAM_VALUE 為準（感測端可能已經把數值限制在範圍內）。
5. 需要同時調高 `TEMP_HOT_WARN` 與 `TEMP_HOT_STRONG` 時先送後者，同時調低時先送前者，以免中途違反限制條件。
6. 每次連線成功後送一次 `PARAM_GET(0xFF)`。500 ms 後還沒有收到的參數，逐一以 PARAM_GET 補讀，規則與上面的重送相同。

### 9.4 TEST 狀態的進出

- 手機以 `PARAM_SET(TEST_MODE, 1)` 進入。感測端只在生命週期為 READY 或 RUNNING、而且連線狀態為 CONNECTED 時接受；其他情況回覆 `RES_REJECTED`。進入後 `lifecycle` 變成 `LC_TEST`，仲裁器停止輸出，馬達只受 HAPTIC_TEST 控制。
- 手機以 `PARAM_SET(TEST_MODE, 0)` 離開，感測端回到 READY。
- **TEST 狀態下沒有任何危險警示**，所以感測端在下列情況必須自行停止馬達並離開 TEST：連線狀態變成 STANDALONE；電量階段離開 `BATT_NORMAL`；發生會進入 ERROR 的異常。前兩種情況回到 READY 之後，再由正常的狀態機決定下一個狀態。
- 進入與離開都會送出 `EVT_LIFECYCLE_CHANGED`。

---

## 10. 心跳、逾時與 XIAO 電源

### 10.1 週期性訊息

| 訊息 | 發送者 | 週期 | 條件 |
| --- | --- | --- | --- |
| `0x40` HEARTBEAT | 感測端 | 200 ms | XIAO 已上電 |
| `0x01` STATUS | 感測端 | 200 ms | XIAO 已上電 |
| `0x41` HEARTBEAT | XIAO | 200 ms | 一律發送；WebSocket 81 有用戶端時也送給手機 |
| `0x20` VISION_RESULT | 手機 | 每幀一次 | 有收到影像時 |

`0x40` 與 STATUS 可以在同一個時間點連續送出，`0x40` 在前。

### 10.2 逾時

下列每一項都是必須實作的要求。時間都從「上一次收到該訊息」起算。

| # | 條件 | 判定者 | 必須做的事 |
| ---: | --- | --- | --- |
| T1 | **500 ms** 內沒有收到 VISION_RESULT | 感測端 | 把視覺結果視為過期，不再用於警示；設定 `ERR_VISION_STALE`；進入警戒距離的物體加註「未知物體」標記。 |
| T2 | **1000 ms** 內沒有收到 `0x41`，或最新的 `0x41` 的 `XF_PHONE_CTRL` 為 0 | 感測端 | 連線狀態 → STANDALONE；如果原本是 CONNECTED，發出連線降級的告知樣式，並送出 `EVT_DEGRADED`（`DEG_LINK`）。沒有收到 `0x41` 時另外設定 `ERR_XIAO_LINK`。 |
| T3 | **3000 ms** 內沒有收到 `0x41` | 感測端 | 強制重啟 XIAO：GPIO 40 拉低 **500 ms** 再拉高（TX 腳的處理見第 10.4 節），送出 `EVT_XIAO_RESET`。重新上電後從上電的時刻重新計算 3000 ms。**連續 3 次**重啟後仍然沒有收到 `0x41` 時，停止重試並設定 `ERR_XIAO_RESET_FAILED`。 |
| T4 | **2000 ms** 內沒有收到 `0x40` | XIAO | 繼續傳送影像；把 `0x41` 的 `XF_SENSOR_ALIVE` 清為 0，讓手機知道感測端沒有回應。 |
| T5 | WebSocket 斷線 | 手機 | 每 **1000 ms** 嘗試重新連線一次。兩條 WebSocket 各自重連。 |
| T6 | WebSocket 81 已連線，但 **2000 ms** 內沒有收到任何訊息 | 手機 | 視為連線已失效，關閉後依 T5 重連。正常情況下每秒至少會收到 5 則 `0x41`。 |

補充規定：

- **VISION_RESULT 同時是手機的心跳。手機沒有偵測到任何東西時也必須送出 n = 0 的 VISION_RESULT**，感測端才能分辨「畫面裡沒有危險物」與「手機沒有在推論」。
- T3 的計數在收到任何一則正確的 `0x41` 時歸零，`ERR_XIAO_RESET_FAILED` 同時清除。停止重試之後 GPIO 40 維持高電位，XIAO 如果之後自己恢復，連線可以照常建立。
- 感測端因為低電量（電量階段一以後）而**刻意**讓 XIAO 斷電時，T2 的 `ERR_XIAO_LINK` 與整個 T3 都不適用。
- T1 只在連線狀態為 CONNECTED 時設定 `ERR_VISION_STALE`；STANDALONE 時視覺結果本來就不可用。
- 感測端內部對感測資料年齡的檢查（ToF 超過 200 ms、熱像超過 500 ms 視為異常）反映在 `ERR_TOF` 與 `ERR_THERMAL`。

### 10.3 沒有專屬回覆的指令

MODE_SET、STREAM_CTRL、CAM_CONFIG 沒有專屬的回覆訊息，手機以週期性訊息確認它們是否生效：

| 指令 | 觀察的欄位 | 等待時間 | 最多共送幾次 |
| --- | --- | --- | ---: |
| MODE_SET | STATUS 的 `info_mode` | 500 ms | 3 |
| STREAM_CTRL | STATUS 的 `stream_flags` | 500 ms | 3 |
| CAM_CONFIG | `0x41` 的 `cam_resolution`、`cam_quality`、`cam_target_fps` | 1000 ms | 3 |

等待時間內觀察到的欄位已經等於要求的值，就算成功；否則重送。全部用完仍然不符時，向使用者顯示失敗。MODE_SET 可能被感測端合理地拒絕（第 8.11 節），此時同樣顯示失敗。CAM_CONFIG 的數值可能被 XIAO 限制在範圍內，手機比對時應以自己先限制過的值為準。

### 10.4 XIAO 斷電期間的 UART 腳位

GPIO 40（`XIAO_EN`）為低時 XIAO 沒有電。此時如果感測端的 TX 腳維持高電位，電流會經過 1 kΩ 電阻灌進未上電的 XIAO。感測端必須照下列順序操作：

**斷電**（T3 的重啟，或低電量階段一）：

1. 停止把新的封包交給 UART，等正在傳送的封包送完。
2. 把 TX 腳（GPIO 17）設為輸入（高阻抗），或設為輸出低電位。
3. 把 GPIO 40 拉低。
4. 斷電期間丟棄 RX 腳（GPIO 18）收到的所有位元組；此時線路可能是低電位，會被 UART 當成一連串 `0x00` 或 framing error。

**上電**：

1. 把 GPIO 40 拉高。
2. 等待至少 10 ms【待驗證】，讓 XIAO 的電源穩定。
3. 把 TX 腳恢復為 UART 功能（閒置為高電位）。
4. 清空 RX 緩衝區，把第 5.7 節的接收狀態重設到步驟 1，並把第 6.2 節中 XIAO 與手機的 `seq` 記錄清除。
5. 開始發送 `0x40` 與 STATUS。XIAO 開機時送出的 115200 bps 文字會被第 5.7 節的演算法丟棄。

開機時 GPIO 40 預設為低（板上有下拉電阻），所以感測端開機後、把 GPIO 40 拉高之前，TX 腳也必須維持輸入或低電位。

---

## 11. 頻寬預算

UART 的容量是 460800 ÷ 10 = **46080 bytes/s**。每個封包的外框佔 8 bytes。下表由 `gen_vectors.py` 計算（封包長度 × 頻率），不是估計值。「常態」是一般使用時持續存在的訊息；「全部同時發生」是把只在錄製、除錯或使用者操作時才出現的訊息也以其上限或假設的頻率全部加進去。

<!-- GEN:BEGIN budget -->
**感測端 TX（GPIO 17）→ XIAO RX（D7）**

| 訊息 | payload (bytes) | UART 封包 (bytes) | 頻率 (Hz) | bytes/s | 計入常態 |
| --- | ---: | ---: | ---: | ---: | --- |
| STATUS | 28 | 36 | 5 | 180 | 是 |
| TOF_FRAME | 128 | 136 | 15 | 2040 | 是 |
| THERMAL_FRAME | 1536 | 1544 | 4 | 6176 | 是 |
| HEARTBEAT 0x40 | 4 | 12 | 5 | 60 | 是 |
| IMU_BATCH（n = 13，僅錄製時） | 166 | 174 | 8 | 1392 | 否 |
| EVENT（假設每秒 5 則） | 16 | 24 | 5 | 120 | 否 |
| PARAM_VALUE（假設每秒 10 則） | 8 | 16 | 10 | 160 | 否 |
| LOG（上限每秒 10 則、每則 128 bytes） | 128 | 136 | 10 | 1360 | 否 |
| TEST_RESULT（上限每秒 10 則、每則 184 bytes） | 184 | 192 | 10 | 1920 | 否 |
| **常態合計** | | | | **8456** | 佔 46080 bytes/s 的 18.35% |
| **全部同時發生的合計** | | | | **13408** | 佔 46080 bytes/s 的 29.10% |

**XIAO TX（D6）→ 感測端 RX（GPIO 18）**

| 訊息 | payload (bytes) | UART 封包 (bytes) | 頻率 (Hz) | bytes/s | 計入常態 |
| --- | ---: | ---: | ---: | ---: | --- |
| VISION_RESULT（n = 3） | 27 | 35 | 10 | 350 | 是 |
| HEARTBEAT 0x41 | 18 | 26 | 5 | 130 | 是 |
| PARAM_SET（上限每秒 10 則） | 8 | 16 | 10 | 160 | 否 |
| PARAM_GET（假設每秒 1 則） | 1 | 9 | 1 | 9 | 否 |
| MODE_SET（假設每秒 1 則） | 1 | 9 | 1 | 9 | 否 |
| HAPTIC_TEST（假設每秒 1 則） | 12 | 20 | 1 | 20 | 否 |
| STREAM_CTRL（假設每秒 1 則） | 1 | 9 | 1 | 9 | 否 |
| TEST_RUN（假設每秒 2 則） | 6 | 14 | 2 | 28 | 否 |
| **常態合計** | | | | **480** | 佔 46080 bytes/s 的 1.04% |
| **全部同時發生的合計** | | | | **715** | 佔 46080 bytes/s 的 1.55% |
<!-- GEN:END budget -->

結論：

- 流量集中在感測端 → XIAO 方向，其中 THERMAL_FRAME 佔了常態流量的七成以上。即使所有訊息同時以上限頻率出現，也只用掉容量的四分之一左右，460800 bps 足夠，不需要升到 921600 bps。
- 傳送 IMU 原始資料只增加 1392 bytes/s，不會造成頻寬不足。
- 一個 THERMAL_FRAME 封包需要 1544 ÷ 46080 = 33.5 ms 才能送完，一個 TOF_FRAME 封包需要 3.0 ms。排在 THERMAL_FRAME 後面的 HEARTBEAT 最多會被延後 33.5 ms，遠小於 1000 ms 的心跳逾時。
- 以上只計算 UART。WebSocket 82 的影像（每幀 10–40 kB【待驗證】，10 fps）不經過 UART。

---

## 12. 測試向量與範例

### 12.1 產生與檢查

```sh
py -3 protocol/tools/gen_vectors.py               # 產生 vectors/ 並印出十六進位
py -3 protocol/tools/gen_vectors.py --update-doc  # 同上，並更新本文件中由腳本產生的區塊
py -3 protocol/tools/gen_vectors.py --check       # 不寫入任何檔案；vectors/ 或本文件過期時以錯誤碼 1 結束
```

腳本只使用 Python 標準函式庫。每次執行都會先做自我檢查：CRC 的檢查值必須是 `0x29B1`；每個範例都必須能被參考接收端解回原來的內容；重新同步測試串流必須解出預期的封包。

- `NN_名稱.uart.bin` 是完整的 UART 封包（含 SOF 與 CRC），`NN` 是十六進位的 `type`。
- **WebSocket 81 的形式**就是同一個檔案去掉最前面 2 bytes 與最後面 2 bytes。
- `82_video_frame.ws82.bin` 是一則 WebSocket 82 訊息。
- `90_resync_stream.uart.bin` 是第 5.7 節的測試串流，不是單一封包。

三邊的編解碼測試都應讀取這些檔案：解碼後的欄位必須等於下面表格中的值，把這些值重新編碼後必須得到位元組完全相同的檔案。

### 12.2 範例

本節以下的內容由 `gen_vectors.py --update-doc` 產生，與 `vectors/` 中的檔案逐位元組相同，請勿手動修改。傾印的每一行開頭是十六進位的位移。

<!-- GEN:BEGIN examples -->
#### `01_status.uart.bin` — STATUS

RUNNING、三個功能全開、已連線、電量 87%（4012 mV）、無錯誤、韌體 0.1.0。

`type` = 0x01、`seq` = 0x2A、`len` = 28、`crc` = 0x5725（線上順序 `25 57`）；整個 UART 封包 36 bytes。

```text
0000  AA 55 01 2A 1C 00 01 03 07 01 00 57 AC 0F 04 01
0010  03 03 00 00 00 00 40 E2 01 00 02 00 01 00 BE 00
0020  01 00 25 57
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `proto_ver` | `01` | 1 |
| 1 | `lifecycle` | `03` | 3 |
| 2 | `info_mode` | `07` | 7 |
| 3 | `conn_state` | `01` | 1 |
| 4 | `batt_stage` | `00` | 0 |
| 5 | `batt_pct` | `57` | 87 |
| 6 | `batt_mv` | `AC 0F` | 4012 |
| 8 | `power_flags` | `04` | 4 |
| 9 | `pattern_id` | `01` | 1 |
| 10 | `active_prio` | `03` | 3 |
| 11 | `stream_flags` | `03` | 3 |
| 12 | `error_flags` | `00 00 00 00` | 0 |
| 16 | `uptime_ms` | `40 E2 01 00` | 123456 |
| 20 | `uart_crc_err` | `02 00` | 2 |
| 22 | `uart_seq_lost` | `01 00` | 1 |
| 24 | `duty_cap` | `BE` | 190 |
| 25 | `fw_major` | `00` | 0 |
| 26 | `fw_minor` | `01` | 1 |
| 27 | `fw_patch` | `00` | 0 |

#### `02_tof_frame.uart.bin` — TOF_FRAME

背景為 400 + 20 × row + 5 × col；zone 28（row 3、col 4）為最近物體 142 mm；zone 0 與 zone 63 無效（0）。

`type` = 0x02、`seq` = 0x2B、`len` = 128、`crc` = 0x4CB7（線上順序 `B7 4C`）；整個 UART 封包 136 bytes。

```text
0000  AA 55 02 2B 80 00 00 00 95 01 9A 01 9F 01 A4 01
0010  A9 01 AE 01 B3 01 A4 01 A9 01 AE 01 B3 01 B8 01
0020  BD 01 C2 01 C7 01 B8 01 BD 01 C2 01 C7 01 CC 01
0030  D1 01 D6 01 DB 01 CC 01 D1 01 D6 01 96 00 8E 00
0040  E5 01 EA 01 EF 01 E0 01 E5 01 EA 01 EF 01 F4 01
0050  F9 01 FE 01 03 02 F4 01 F9 01 FE 01 03 02 08 02
0060  0D 02 12 02 17 02 08 02 0D 02 12 02 17 02 1C 02
0070  21 02 26 02 2B 02 1C 02 21 02 26 02 2B 02 30 02
0080  35 02 3A 02 00 00 B7 4C
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `dist_mm[64]` | `00 00 95 01 9A 01 9F 01 A4 01 A9 01 …` | 0, 405, 410, 415, 420, 425, …（共 64 個） |

#### `03_thermal_frame.uart.bin` — THERMAL_FRAME

背景為 2400 + 3 × row + 2 × col；row 10–13、col 14–17 為 62.34 ℃ 的熱區；pixel 0 為 −5.50 ℃；pixel 767 為無效值（−32768）。

`type` = 0x03、`seq` = 0x2C、`len` = 1536、`crc` = 0x4B92（線上順序 `92 4B`）；整個 UART 封包 1544 bytes。

```text
0000  AA 55 03 2C 00 06 DA FD 62 09 64 09 66 09 68 09
0010  6A 09 6C 09 6E 09 70 09 72 09 74 09 76 09 78 09
0020  7A 09 7C 09 7E 09 80 09 82 09 84 09 86 09 88 09
....  (1472 bytes omitted, offsets 0x0030-0x05EF)
05F0  CF 09 D1 09 D3 09 D5 09 D7 09 D9 09 DB 09 DD 09
0600  DF 09 E1 09 00 80 92 4B
```

上面的傾印省略了中段，完整內容以檔案為準。檔案 SHA-256：`fc4cc72277857240784f63d95eb64e0cb67fbda12bd71f8050f85b8041952995`。

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `temp_c100[768]` | `DA FD 62 09 64 09 66 09 68 09 6A 09 …` | -550, 2402, 2404, 2406, 2408, 2410, …（共 768 個） |

#### `04_imu_batch.uart.bin` — IMU_BATCH

13 筆取樣（125 ms）；加速度 ±4 g、陀螺儀 ±2000 dps；第 i 筆為 (100+i, −200−i, 8192, 10i, −10i, 3)。

`type` = 0x04、`seq` = 0x2D、`len` = 166、`crc` = 0x6056（線上順序 `56 60`）；整個 UART 封包 174 bytes。

```text
0000  AA 55 04 2D A6 00 08 E2 01 00 28 0A 0D 68 04 10
0010  64 00 38 FF 00 20 00 00 00 00 03 00 65 00 37 FF
0020  00 20 0A 00 F6 FF 03 00 66 00 36 FF 00 20 14 00
0030  EC FF 03 00 67 00 35 FF 00 20 1E 00 E2 FF 03 00
0040  68 00 34 FF 00 20 28 00 D8 FF 03 00 69 00 33 FF
0050  00 20 32 00 CE FF 03 00 6A 00 32 FF 00 20 3C 00
0060  C4 FF 03 00 6B 00 31 FF 00 20 46 00 BA FF 03 00
0070  6C 00 30 FF 00 20 50 00 B0 FF 03 00 6D 00 2F FF
0080  00 20 5A 00 A6 FF 03 00 6E 00 2E FF 00 20 64 00
0090  9C FF 03 00 6F 00 2D FF 00 20 6E 00 92 FF 03 00
00A0  70 00 2C FF 00 20 78 00 88 FF 03 00 56 60
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `t_first_ms` | `08 E2 01 00` | 123400 |
| 4 | `first_index` | `28 0A` | 2600 |
| 6 | `n` | `0D` | 13 |
| 7 | `odr_hz` | `68` | 104 |
| 8 | `accel_fs_g` | `04` | 4 |
| 9 | `gyro_fs_125dps` | `10` | 16 |
| 10 | `samples[13] (ax,ay,az,gx,gy,gz)` | `64 00 38 FF 00 20 00 00 00 00 03 00 …` | 100, -200, 8192, 0, 0, 3, …（共 78 個） |

#### `05_event.uart.bin` — EVENT

EVT_ALERT_ON：尖銳物警示（blade），距離 142 mm，由影像幀 1234 觸發，呈現樣式 PAT_DANGER。

`type` = 0x05、`seq` = 0x2E、`len` = 16、`crc` = 0xF45C（線上順序 `5C F4`）；整個 UART 封包 24 bytes。

```text
0000  AA 55 05 2E 10 00 44 E2 01 00 01 01 01 20 00 00
0010  8E 00 D2 04 00 00 5C F4
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `t_ms` | `44 E2 01 00` | 123460 |
| 4 | `event_id` | `01` | 1 |
| 5 | `a` | `01` | 1 |
| 6 | `b` | `01` | 1 |
| 7 | `c` | `20` | 32 |
| 8 | `v1` | `00 00` | 0 |
| 10 | `v2` | `8E 00` | 142 |
| 12 | `v3` | `D2 04 00 00` | 1234 |

#### `06_param_value.uart.bin` — PARAM_VALUE

回覆 TEMP_HOT_WARN = 55.00 ℃，結果 OK。

`type` = 0x06、`seq` = 0x2F、`len` = 8、`crc` = 0x06C2（線上順序 `C2 06`）；整個 UART 封包 16 bytes。

```text
0000  AA 55 06 2F 08 00 01 00 00 00 7C 15 00 00 C2 06
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `param_id` | `01` | 1 |
| 1 | `result` | `00` | 0 |
| 2 | `reserved` | `00 00` | 0 |
| 4 | `value` | `7C 15 00 00` | 5500 |

#### `07_log.uart.bin` — LOG

INFO 等級，文字為 "tof ok 15Hz"（UTF-8，無結尾 NUL）。

`type` = 0x07、`seq` = 0x30、`len` = 12、`crc` = 0x684B（線上順序 `4B 68`）；整個 UART 封包 20 bytes。

```text
0000  AA 55 07 30 0C 00 01 74 6F 66 20 6F 6B 20 31 35
0010  48 7A 4B 68
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `level` | `01` | 1 |
| 1 | `text` | `74 6F 66 20 6F 6B 20 31 35 48 7A` | "tof ok 15Hz" |

#### `08_test_result.uart.bin` — TEST_RESULT

電池檢查正常，3899 mV，說明文字為 "電池 3.90 V"（UTF-8，無結尾 NUL）。

`type` = 0x08、`seq` = 0x31、`len` = 17、`crc` = 0xEFA0（線上順序 `A0 EF`）；整個 UART 封包 25 bytes。

```text
0000  AA 55 08 31 11 00 06 01 3B 0F E9 9B BB E6 B1 A0
0010  20 33 2E 39 30 20 56 A0 EF
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `item` | `06` | 6 |
| 1 | `verdict` | `01` | 1 |
| 2 | `value` | `3B 0F` | 3899 |
| 4 | `text` | `E9 9B BB E6 B1 A0 20 33 2E 39 30 20 …` | "電池 3.90 V" |

#### `20_vision_result.uart.bin` — VISION_RESULT（n = 2）

影像幀 1234，推論 23 ms，兩筆偵測：blade（信心 230/255）與 scissors（141/255）。

`type` = 0x20、`seq` = 0x10、`len` = 21、`crc` = 0xE716（線上順序 `16 E7`）；整個 UART 封包 29 bytes。

```text
0000  AA 55 20 10 15 00 D2 04 17 00 06 12 0F 00 02 01
0010  E6 80 8C 3C 16 04 8D 28 C8 32 30 16 E7
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `frame_id` | `D2 04` | 1234 |
| 2 | `infer_ms` | `17 00` | 23 |
| 4 | `capture_ms` | `06 12 0F 00` | 987654 |
| 8 | `n` | `02` | 2 |
| 9 | `det[0] (class,conf,cx,cy,w,h)` | `01 E6 80 8C 3C 16` | 1, 230, 128, 140, 60, 22 |
| 15 | `det[1] (class,conf,cx,cy,w,h)` | `04 8D 28 C8 32 30` | 4, 141, 40, 200, 50, 48 |

#### `20_vision_result_empty.uart.bin` — VISION_RESULT（n = 0）

影像幀 1235 沒有偵測到任何東西。這則訊息仍然必須送出（第 10.2 節）。

`type` = 0x20、`seq` = 0x11、`len` = 9、`crc` = 0x116A（線上順序 `6A 11`）；整個 UART 封包 17 bytes。

```text
0000  AA 55 20 11 09 00 D3 04 15 00 6A 12 0F 00 00 6A
0010  11
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `frame_id` | `D3 04` | 1235 |
| 2 | `infer_ms` | `15 00` | 21 |
| 4 | `capture_ms` | `6A 12 0F 00` | 987754 |
| 8 | `n` | `00` | 0 |

#### `21_param_set.uart.bin` — PARAM_SET

把 TEMP_HOT_WARN 設為 55.00 ℃。

`type` = 0x21、`seq` = 0x12、`len` = 8、`crc` = 0xB4EE（線上順序 `EE B4`）；整個 UART 封包 16 bytes。

```text
0000  AA 55 21 12 08 00 01 00 00 00 7C 15 00 00 EE B4
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `param_id` | `01` | 1 |
| 1 | `reserved0` | `00` | 0 |
| 2 | `reserved1` | `00 00` | 0 |
| 4 | `value` | `7C 15 00 00` | 5500 |

#### `22_param_get.uart.bin` — PARAM_GET

讀取全部參數（0xFF）。

`type` = 0x22、`seq` = 0x13、`len` = 1、`crc` = 0xF480（線上順序 `80 F4`）；整個 UART 封包 9 bytes。

```text
0000  AA 55 22 13 01 00 FF 80 F4
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `param_id` | `FF` | 255 |

#### `23_mode_set.uart.bin` — MODE_SET

開啟尖銳物與熱像，關閉輔助抓取。

`type` = 0x23、`seq` = 0x14、`len` = 1、`crc` = 0x216F（線上順序 `6F 21`）；整個 UART 封包 9 bytes。

```text
0000  AA 55 23 14 01 00 03 6F 21
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `info_mode` | `03` | 3 |

#### `24_haptic_test.uart.bin` — HAPTIC_TEST

試次標籤 7：ERM2 以 duty 160 持續震動 500 ms（PAT_TEST_CONST）。

`type` = 0x24、`seq` = 0x15、`len` = 12、`crc` = 0x6508（線上順序 `08 65`）；整個 UART 封包 20 bytes。

```text
0000  AA 55 24 15 0C 00 07 00 80 0F F4 01 00 A0 00 00
0010  00 00 08 65
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `tag` | `07 00` | 7 |
| 2 | `pattern_id` | `80` | 128 |
| 3 | `unit_10ms` | `0F` | 15 |
| 4 | `duration_ms` | `F4 01` | 500 |
| 6 | `duty[6]` | `00 A0 00 00 00 00` | 0, 160, 0, 0, 0, 0 |

#### `25_stream_ctrl.uart.bin` — STREAM_CTRL

開啟 ToF 與熱像串流，關閉 IMU 與 LOG。

`type` = 0x25、`seq` = 0x16、`len` = 1、`crc` = 0x0182（線上順序 `82 01`）；整個 UART 封包 9 bytes。

```text
0000  AA 55 25 16 01 00 03 82 01
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `stream_flags` | `03` | 3 |

#### `26_test_run.uart.bin` — TEST_RUN

讓 ERM3 以強度 160 震動 500 ms。

`type` = 0x26、`seq` = 0x17、`len` = 6、`crc` = 0x1811（線上順序 `11 18`）；整個 UART 封包 14 bytes。

```text
0000  AA 55 26 17 06 00 10 03 A0 00 F4 01 11 18
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `item` | `10` | 16 |
| 1 | `arg` | `03` | 3 |
| 2 | `value` | `A0` | 160 |
| 3 | `reserved` | `00` | 0 |
| 4 | `ms` | `F4 01` | 500 |

#### `40_heartbeat_sensor.uart.bin` — HEARTBEAT（感測端 → XIAO）

協定版本 1，電量階段 NORMAL，87%。

`type` = 0x40、`seq` = 0x80、`len` = 4、`crc` = 0x8B2A（線上順序 `2A 8B`）；整個 UART 封包 12 bytes。

```text
0000  AA 55 40 80 04 00 01 00 57 00 2A 8B
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `proto_ver` | `01` | 1 |
| 1 | `batt_stage` | `00` | 0 |
| 2 | `batt_pct` | `57` | 87 |
| 3 | `reserved` | `00` | 0 |

#### `41_heartbeat_xiao.uart.bin` — HEARTBEAT（XIAO → 感測端與手機）

手機兩條 WebSocket 都已連線、相機正常、感測端有回應；實際 10 fps、RSSI −52 dBm；相機設定 VGA／品質 12／目標 10 fps。

`type` = 0x41、`seq` = 0x90、`len` = 18、`crc` = 0x746C（線上順序 `6C 74`）；整個 UART 封包 26 bytes。

```text
0000  AA 55 41 90 12 00 01 0F 0A CC E2 D4 01 00 00 00
0010  00 00 01 0C 0A 00 01 00 6C 74
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `proto_ver` | `01` | 1 |
| 1 | `flags` | `0F` | 15 |
| 2 | `fps` | `0A` | 10 |
| 3 | `rssi_dbm` | `CC` | -52 |
| 4 | `uptime_ms` | `E2 D4 01 00` | 120034 |
| 8 | `uart_crc_err` | `00 00` | 0 |
| 10 | `uart_seq_lost` | `00 00` | 0 |
| 12 | `cam_resolution` | `01` | 1 |
| 13 | `cam_quality` | `0C` | 12 |
| 14 | `cam_target_fps` | `0A` | 10 |
| 15 | `fw_major` | `00` | 0 |
| 16 | `fw_minor` | `01` | 1 |
| 17 | `fw_patch` | `00` | 0 |

#### `42_cam_config.uart.bin` — CAM_CONFIG

VGA、JPEG 品質 12、目標 10 fps。這則訊息只會出現在 WebSocket 81 上，UART 形式的檔案僅供編解碼測試。

`type` = 0x42、`seq` = 0x17、`len` = 4、`crc` = 0x8CC8（線上順序 `C8 8C`）；整個 UART 封包 12 bytes。

```text
0000  AA 55 42 17 04 00 01 0C 0A 00 C8 8C
```

| payload 位移 | 欄位 | 位元組 | 值 |
| ---: | --- | --- | --- |
| 0 | `resolution` | `01` | 1 |
| 1 | `jpeg_quality` | `0C` | 12 |
| 2 | `target_fps` | `0A` | 10 |
| 3 | `reserved` | `00` | 0 |

#### `82_video_frame.ws82.bin` — WebSocket 82 影像訊息

`frame_id` = 1234、`capture_ms` = 987654，後面接 4 bytes 的假 JPEG（只有 SOI 與 EOI，用來測試標頭解析，不是可以解碼的影像）。這個檔案是 WebSocket 82 的訊息內容，沒有 SOF 也沒有 CRC。

```text
0000  D2 04 06 12 0F 00 FF D8 FF D9
```

#### `90_resync_stream.uart.bin` — 重新同步測試串流

這個檔案模擬感測端 RX 腳上可能出現的一段位元組（共 124 bytes），用來測試第 5.7 節的接收演算法。內容依序為：一段開機文字、一個落單的 `0xAA`、一個正確的 HEARTBEAT `0x41`、一個宣稱 `len` = 16 的假 SOF（它宣稱的範圍蓋到下一個封包）、一個正確的 VISION_RESULT（n = 0）、一個 `len` = 65535 的假 SOF、一個 payload 有位元錯誤的 MODE_SET、一個前面多了一個 `0xAA` 的正確 PARAM_SET，最後是一個被截斷的 HAPTIC_TEST。

```text
0000  45 53 50 2D 52 4F 4D 3A 65 73 70 33 32 73 33 2D
0010  32 30 32 31 30 33 32 37 0D 0A 00 FF AA 00 AA 55
0020  41 90 12 00 01 0F 0A CC E2 D4 01 00 00 00 00 00
0030  01 0C 0A 00 01 00 6C 74 AA 55 02 07 10 00 11 22
0040  33 AA 55 20 11 09 00 D3 04 15 00 6A 12 0F 00 00
0050  6A 11 AA 55 03 01 FF FF AA 55 23 14 01 00 02 6F
0060  21 AA AA 55 21 12 08 00 01 00 00 00 7C 15 00 00
0070  EE B4 AA 55 24 15 0C 00 07 00 80 0F
```

正確的接收端必須恰好交出下列 3 個封包，順序相同：

| # | type | seq | payload (bytes) |
| ---: | --- | --- | ---: |
| 1 | `0x41` | `0x90` | 18 |
| 2 | `0x20` | `0x11` | 9 |
| 3 | `0x21` | `0x12` | 8 |

參考實作（本腳本的 `parse_stream`，把檔案結尾視同位元組間隔逾時）得到的統計為：CRC 錯誤 2 次、`len` 超過上限 1 次、未收完而放棄 1 次、丟棄的位元組 65 個。以 1536 或 64 作為長度上限，結果相同。
<!-- GEN:END examples -->

---

## 13. 修訂紀錄

| 日期 | 協定版本 | 內容 |
| --- | ---: | --- |
| 2026/12/03 | 1 | 初版 |
| 2026/12/20 | 1 | `info_mode` 由「導航／溫度」二選一改為三個獨立開關的位元遮罩（7.2、8.1、8.11）；`duty_cap` 在電壓未知或接 USB 時改以 4400 mV 計算（8.1）。此時還沒有任何韌體或 App 使用舊定義，所以版本維持 1。麵包板版沒有接 GPIO 40，不實作 T3 的強制重啟，只設定 `ERR_XIAO_LINK`；離開 TEST 狀態後直接回到 RUNNING。 |
| 2026/12/20 | 1 | VISION_RESULT 補充「看不清楚時不送」（8.8）。麵包板版不能切斷 XIAO 電源，所以 XIAO 從 `0x40` 得知電量階段一以上時自己關閉相機與 Wi-Fi，只保留 `0x41`；恢復為 `BATT_NORMAL` 後重新開機。 |
| 2026/12/21 | 1 | 新增硬體測試：`0x26` TEST_RUN、`0x08` TEST_RESULT 與列舉 7.16（8.17、8.18）。原本獨立的測試韌體併進感測端韌體，手機與序列埠都能操作。XIAO 不需要改轉送規則。韌體 0.1.x 會忽略 `0x26`，手機以 STATUS 的韌體版本（0.2.0 以上）判斷能不能測試。 |
