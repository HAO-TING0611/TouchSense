# 感測端韌體（手背 DevKitC-1，ESP32-S3 N16R8）

讀 ToF 與熱像，決定要不要警示，控制 6 顆震動模組。不開 Wi-Fi 與藍牙，對外只有接到 XIAO 的 UART（協定見 `protocol/PROTOCOL.md`）。沒有手機或 XIAO 時照常運作。

目前是麵包板版：沒有 IMU、沒有指尖電極，GPIO 40（XIAO 電源開關）沒有接。

| 位置 | 內容 |
| --- | --- |
| `src/core/` | 判斷邏輯，不含 Arduino 函式，可以在電腦上測試 |
| `src/core/vocab.cpp` | 震動樣式。目前是暫定值，震動預實驗之後只改這個檔案 |
| `src/core/bench.*` | 馬達測試與測試指令、結果的佇列 |
| `src/hal/` | 感測器、馬達、電量、OLED、序列埠指令 |
| `src/hal/touchsense_logo.h` | OLED 開機畫面的 Logo（128×64 點陣），由專題資料夾的 `Logo\build_logo.py` 產生，不要手改 |
| `src/hal/selftest.cpp` | 硬體測試：逐項檢查與線路監看 |
| `src/config.h` | 腳位與感測器安裝方向 |
| `build_opt.h` | 編譯選項，也會套用到函式庫：關掉 ToF 用不到的輸出、小數常數用單精度。裡面不能寫註解 |
| `test/` | 電腦上跑的測試 |

## 電腦測試

不需要開發板，需要 `g++`（Code::Blocks 內附的也可以）：

```
test\run.cmd
```

改了 `src/core/` 就要跑一次。其中 `rule1`–`rule5` 對應專題筆記 5.8 的五條安全規則。

## 編譯與燒錄

開發板選項：ESP32S3 Dev Module、USB CDC On Boot = Enabled、Flash Size = 16MB、PSRAM = OPI PSRAM、Partition Scheme = 16M Flash (3MB APP/9.9MB FATFS)。

函式庫：Adafruit MLX90640、SparkFun VL53L5CX Arduino Library、U8g2。

接 USB 燒錄時，手套的電源開關要切到 OFF。

## 序列埠指令（115200）

| 指令 | 作用 |
| --- | --- |
| `status` | 目前的距離、溫度、開關、正在播的震動 |
| `feat 0`–`feat 7` | 功能開關：尖銳物 1 + 熱像 2 + 輔助抓取 4 |
| `sim sharp`／`sim clear`／`sim off` | 假裝手機：一直看到刀片／已連線但沒看到東西／關掉 |
| `params`、`set hot 4000` | 看設定、改設定。溫度單位 0.01 °C，距離單位 mm |
| `stats` | 幀數、錯誤數、最長間隔、控制迴圈最慢時間（µs） |
| `dist on`、`therm on` | 送出原始畫面，格式和 `bb_test` 相同 |

## 硬體測試

原本獨立的 `bb_test` 和 `line_watch` 已經併進來，不用再換韌體。三個地方操作的是同一套測試：

- **手機**：連上手套的 Wi-Fi，用瀏覽器開 `http://192.168.4.1`（XIAO 的 `vision` 韌體提供，要 0.2.0 以上）。
- **電腦**：`麵包板版\測試韌體\測試面板.html`，用 USB 連 DevKit。
- **序列埠**：下表的指令。結果是 `@R 項目 PASS|FAIL|INFO 說明`。

| 指令 | 作用 |
| --- | --- |
| `all` | 依序做下面八項，最後印 `@DONE` |
| `scan`、`i2c1` | 感測頭、手背兩條 I2C 的線路與裝置 |
| `mlx`、`tof`、`bat`、`oled` | 熱像、距離、電池、螢幕 |
| `uart`、`cam` | 和 XIAO 的連線、XIAO 的相機 |
| `m 3 160 500` | 模組 3 以強度 160 震 500 ms。0 = 六顆一起，最久 5 秒 |
| `seq`、`ramp 3` | 依序震六顆；模組 3 從強度 40 開始遞增，找最小啟動強度 |
| `buz 200`、`led r` | 蜂鳴器、板載燈（`r`、`g`、`b`、`off`） |
| `watch 60` | 監看感測頭的 SDA、SCL 60 秒，搖線找斷線、短路到地或碰到 3V3 |
| `stop` | 停止所有測試 |

- 測試時危險偵測照常運作，一出現危險警示就停止馬達測試。**例外是 `watch`**：感測器停讀，期間沒有任何警示，時間到會自動恢復。
- `watch` 時的燈：綠 = 正常，紅 = SDA，藍 = SCL，紫 = 兩條都有問題；每出現一次異常蜂鳴器響一聲。結束時若有線碰到 3V3，感測器不會恢復，修好後再監看一次或重開機。

## 改程式時要注意

- 兩顆感測器各用一個任務，也**各用自己的 `TwoWire` 物件**（`thermalWire` 與 `tofWire`）。共用同一個物件時，接收緩衝區會互相蓋掉，熱像會一直讀取失敗。
- 功能開關改變時，震動會確認一次；如果被危險警示擋住超過 2 秒就不補播。手機要自己看 `STATUS` 的 `info_mode`。

## 還沒確認的事

- 左右與上下方向（`config.h` 的 `FLIP`）要在手上實際確認。
- 馬達最低啟動強度還沒量，`vocab.cpp` 的強度是估計值。
- 相機和 ToF 的方向沒有對齊：尖銳物警示用整個視野的最近距離。
