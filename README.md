<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/logo-dark.svg">
  <img src="docs/readme/logo.svg" width="280" alt="觸見 TouchSense">
</picture>

### 在觸碰前預知危險

<img src="docs/readme/hero.webp" width="100%" alt="戴著觸見的手停在一杯熱飲前：杯子被框起來，標著 62°，手背的馬達正在震動">

<sub>電腦繪製的示意圖，手套的外型是設計中的下一版。</sub>

東西燙不燙，用看的看不出來。觸見是戴在手上的感測手套：手碰到東西之前，它先看前方的溫度、距離和尖銳物，有危險就震動提醒，也能用震動指出要拿的東西在哪一邊。

**溫度警示 · 輔助抓取 · 尖銳物警示 · 手機即時畫面**

溫度和距離由手套自己判斷，沒有手機也會提醒。尖銳物由手機辨識，相機畫面不存檔、不上傳。

[看實際畫面](#看實際畫面) · [怎麼運作](#怎麼運作) · [安裝 App](#安裝-app) · [燒錄韌體](#燒錄韌體) · [沒有手套也能試](#沒有手套也能試) · [目前狀態](#目前狀態) · [授權](#授權與來源)

![狀態 開發中](https://img.shields.io/badge/%E7%8B%80%E6%85%8B-%E9%96%8B%E7%99%BC%E4%B8%AD-0A7580?style=flat-square)
![Android 16 以上](https://img.shields.io/badge/Android-16%2B-0A7580?style=flat-square)
![硬體 ESP32-S3](https://img.shields.io/badge/%E7%A1%AC%E9%AB%94-ESP32--S3-0A7580?style=flat-square)
![韌體 0.2.0](https://img.shields.io/badge/%E9%9F%8C%E9%AB%94-0.2.0-0A7580?style=flat-square)
![通訊協定 v1](https://img.shields.io/badge/%E9%80%9A%E8%A8%8A%E5%8D%94%E5%AE%9A-v1-0A7580?style=flat-square)
[![程式碼 MIT](https://img.shields.io/badge/%E7%A8%8B%E5%BC%8F%E7%A2%BC-MIT-0A7580?style=flat-square)](LICENSE)

<a href="#安裝-app"><img src="docs/readme/button-app.svg" height="48" alt="安裝 App"></a>
&nbsp;
<a href="#燒錄韌體"><img src="docs/readme/button-firmware.svg" height="48" alt="燒錄韌體"></a>
&nbsp;
<a href="protocol/PROTOCOL.md"><img src="docs/readme/button-protocol.svg" height="48" alt="通訊協定"></a>

</div>

> [!WARNING]
> 觸見還在開發階段，沒有正式版本。它是原型，不是防護用具。感測器和辨識都可能漏掉危險，不要用它代替隔熱手套或平常的小心。

## 看實際畫面

<table>
<tr>
<td width="25%" align="center" valign="top"><img src="docs/screenshots/now.webp" width="100%" alt="主頁：蘋果有白色框角，刀子有紫色框，下面寫著刀子、33 公分"><br><b>抓取和尖銳物</b><br><sub>白色框角是手要拿的東西，紫色框是尖銳物</sub></td>
<td width="25%" align="center" valign="top"><img src="docs/screenshots/warning.webp" width="100%" alt="主頁：杯子的燙處有橘色輪廓，下面的卡片變成橘色，寫著 62°、很燙、24 公分"><br><b>高溫警示</b><br><sub>燙的地方描邊，卡片寫出手套正在怎麼震</sub></td>
<td width="25%" align="center" valign="top"><img src="docs/screenshots/alerts.webp" width="100%" alt="警報頁：刀刃、很燙、偏熱、很冰，每一則都有時間"><br><b>警報</b><br><sub>每次警示都會記下來，可以照種類找</sub></td>
<td width="25%" align="center" valign="top"><img src="docs/screenshots/glove.webp" width="100%" alt="手套頁：可以點零件看狀態的 3D 線條圖，下面是各項設定"><br><b>手套</b><br><sub>點零件看狀態，也在這裡改設定</sub></td>
</tr>
</table>

App 連著模擬的手套，鏡頭裡的場景是電腦繪製的。

## 怎麼運作

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/readme/how-dark.svg">
    <img src="docs/readme/how.svg" width="600" alt="手套裡有兩塊板子。熱像儀和距離感測器接感測板，感測板判斷危險，控制四顆震動馬達和小螢幕。相機接影像板。兩塊板子互相連接，影像板用 Wi-Fi 和手機 App 連線，手機辨識尖銳物、顯示畫面。">
  </picture>
</p>

| 前方有什麼 | 手套怎麼震 |
|---|---|
| 50° 以上的東西 | 四顆一起：兩長，停久一點 |
| 60° 以上的東西 | 四顆一起：兩長，停一下 |
| 5° 以下的東西 | 四顆一起：一長兩短 |
| 15 公分以內的刀、剪刀這類尖銳物（由手機辨識） | 四顆一起：三短一長 |
| 可以拿的東西 | 左、前、右三顆指出它在哪一邊，越近越密 |

溫度警示、輔助抓取、尖銳物警示可以分開開關，溫度和距離可以在 App 裡調整。

刀平放在桌上、手又平平地伸過去時，手套常常太晚才看到它，也可能完全不提醒。

## 充電

1. 先把手套脫下來，充電時不要戴著。
2. 充電線插進手背盒子靠手腕那一面、拇指側單獨的那個 USB-C 孔，盒子裡的充電燈會亮。旁邊長孔裡的兩個和感測頭上的一個只用來燒錄，不會充電。
3. 電源開關在小指那一側，切到 OFF 也能充電。

電量低於 20% 時，手套的燈變成紅色慢閃。低於 3% 時手套提醒一次，之後不再警示，要充電才會恢復。

## 安裝 App

需要 Android 16 以上的手機。這是開發版，不是正式版本。

1. 用手機下載 **[TouchSense.apk](https://github.com/HAO-TING0611/TouchSense/releases/download/app-v1.0/TouchSense.apk)**（約 140 MB）。
2. 下載完打開檔案。手機詢問時，允許這個瀏覽器安裝應用程式，再按「安裝」。
3. 打開手套，在 App 按「開始連線」，同意加入手套的熱點 `TouchSense-XXXX`。

   改過熱點密碼的話，先點「手機的熱點或同一個 Wi-Fi」，在「手套的熱點」填新密碼，再按「用熱點連線」。

手機擋下安裝時，改用 USB：打開手機的 USB 偵錯，接上電腦，用 [adb](https://developer.android.com/tools/releases/platform-tools) 執行 `adb install TouchSense.apk`。Google 從 2027 年起會在全球[限制沒有登記的開發者](https://developer.android.com/developer-verification)，USB 安裝不受影響。

各版本的已知問題寫在 [Releases](https://github.com/HAO-TING0611/TouchSense/releases)。

<details>
<summary>自己編譯</summary>

需要 USB 傳輸線和新版的 [Android Studio](https://developer.android.com/studio)。

1. 下載程式碼，或在這一頁按「Code → Download ZIP」再解壓縮：

   ```sh
   git clone https://github.com/HAO-TING0611/TouchSense.git
   ```

2. 打開手機的 USB 偵錯：在「設定 → 關於手機」連點「版本號碼」七次，再到「開發人員選項」打開「USB 偵錯」。選單名稱會因廠牌不同。
3. 手機接上電腦，用 Android Studio 開啟 `TouchSense` 資料夾，等它同步完成。
4. 手機上已經有下載來的 App 時，先移除它。兩邊的簽章不同，不能直接更新。
5. 打開 Android Studio 的 Terminal，執行：

   ```sh
   .\gradlew.bat :app:installRelease     # Windows
   ./gradlew :app:installRelease         # macOS、Linux
   ```

   請裝 `release` 版。直接按 Run 裝的是 `debug` 版，辨識會慢很多。

   這樣編出來的 `release` 版只能裝在手機上。要裝進電腦的模擬器，指令後面加 `-Pemulator`。

出現 `JAVA_HOME is not set` 時，把 `JAVA_HOME` 設成 Android Studio 內附的 JDK（安裝資料夾裡的 `jbr`）。Gradle 需要 JDK 17 以上。

</details>

## 燒錄韌體

手套裡有兩塊開發板，要各燒一次。

> [!WARNING]
> 接 USB 之前先斷開手套自己的電源，避免兩邊同時供電：
> - 燒**感測板**：把手套的電源開關切到 OFF，再拔掉 JP1（麵包板版是第 9 號線）。
> - 燒**影像板**：先拔掉 JP2（麵包板版是 8 芯線第 2、3 芯共用的插頭）。接著 USB 時這個插頭帶 3.3 V，要包好，不能碰到別的金屬。
>
> 燒完先拔掉 USB，再把 JP1、JP2 接回去。

1. 安裝 [Arduino IDE](https://www.arduino.cc/en/software)。在「偏好設定」的「其他開發版管理員網址」（Additional Boards Manager URLs）加入：

   ```text
   https://espressif.github.io/arduino-esp32/package_esp32_index.json
   ```

2. 在「開發板管理員」安裝 **esp32**（Espressif Systems，測過 3.3.11），在「程式庫管理員」安裝下表的函式庫。
3. 打開 `.ino` 檔，照下表選好「工具」選單的選項，按「上傳」。

   | | 感測板 | 影像板 |
   |---|---|---|
   | 哪一塊 | ESP32-S3-DevKitC-1（N16R8） | Seeed Studio XIAO ESP32S3 Sense |
   | 檔案 | [`firmware/sensor/sensor.ino`](firmware/sensor) | [`firmware/vision/vision.ino`](firmware/vision) |
   | 函式庫 | Adafruit MLX90640<br>SparkFun VL53L5CX Arduino Library 1.0.3<br>U8g2 | WebSockets（Markus Sattler）2.7.2 |
   | 開發板 | ESP32S3 Dev Module | XIAO_ESP32S3 |
   | PSRAM | OPI PSRAM | OPI PSRAM |
   | USB CDC On Boot | Enabled | 不用改 |
   | Flash Size | 16MB | 不用改 |
   | Partition Scheme | 16M Flash (3MB APP/9.9MB FATFS) | 不用改 |

   影像板要接上 2.4 GHz 天線，沒有天線時訊號很弱，放在旁邊也會斷線。

   影像板一直傳不上去時，按住板子上的 BOOT 再接 USB，接好後放開，再上傳一次。

4. 改熱點密碼：影像板接著 USB，打開「序列埠監控窗」（115200），輸入 `appw 新密碼`（8 到 63 個字），再重新開機。
5. 拔掉 USB，接回 JP1 和 JP2，打開手套。手機或電腦連上 Wi-Fi `TouchSense-XXXX`，用瀏覽器開 `http://192.168.4.1`，就能逐項測試感測器、馬達和相機。

> [!IMPORTANT]
> 第 4 步不要省略。預設密碼 `touchsense` 寫在這個公開的倉庫裡，知道密碼的人在附近就能看到相機畫面、改手套的設定。

<details>
<summary>用指令編譯（arduino-cli）</summary>

```sh
arduino-cli config add board_manager.additional_urls https://espressif.github.io/arduino-esp32/package_esp32_index.json
arduino-cli core update-index
arduino-cli core install esp32:esp32@3.3.11
arduino-cli lib install "Adafruit MLX90640" "SparkFun VL53L5CX Arduino Library@1.0.3" "U8g2" "WebSockets@2.7.2"

# 感測板
arduino-cli compile --fqbn "esp32:esp32:esp32s3:CDCOnBoot=cdc,FlashSize=16M,PSRAM=opi,PartitionScheme=app3M_fat9M_16MB" firmware/sensor
arduino-cli upload  --fqbn "esp32:esp32:esp32s3:CDCOnBoot=cdc,FlashSize=16M,PSRAM=opi,PartitionScheme=app3M_fat9M_16MB" -p COM3 firmware/sensor

# 影像板
arduino-cli compile --fqbn "esp32:esp32:XIAO_ESP32S3:PSRAM=opi" firmware/vision
arduino-cli upload  --fqbn "esp32:esp32:XIAO_ESP32S3:PSRAM=opi" -p COM4 firmware/vision
```

`COM3`、`COM4` 換成自己的連接埠，用 `arduino-cli board list` 查。

</details>

序列埠指令、硬體測試和電腦上的測試，寫在[感測板](firmware/sensor/README.md)和[影像板](firmware/vision/README.md)的說明裡。

## 沒有手套也能試

電腦可以假裝成手套，只需要 Python 3，不用另外裝套件：

```sh
python tools/fake_glove/fake_glove.py
```

在 Android 16 以上的模擬器安裝 App（把 APK 拖進模擬器的視窗；自己編譯時要加 `-Pemulator`），打開後點「手機的熱點或同一個 Wi-Fi」，「手套的位址」填 `10.0.2.2`，按「用位址連線」。

連上之後，在模擬手套的視窗輸入指令：`hot 62` 讓前方變燙，`img C:/photo.jpg` 讓相機看到一張照片。執行時會列出全部指令。

## 資料夾

| 位置 | 內容 |
|---|---|
| [`app`](app) | 手機 App（Kotlin、Jetpack Compose）。[怎麼連手套、畫面規則](docs/app-link.md) |
| [`firmware/sensor`](firmware/sensor)、[`firmware/vision`](firmware/vision) | 感測板和影像板的韌體 |
| [`protocol`](protocol) | 兩塊板子和手機之間的通訊協定，附測試資料 |
| [`tools/fake_glove`](tools/fake_glove) | 模擬手套 |
| [`tools/pc_vision`](tools/pc_vision) | 用電腦代替手機做辨識、錄資料、校正感測器、訓練模型 |
| [`tools/glove_model`](tools/glove_model) | 把手套的 3D 模型轉成 App 裡的線條圖 |
| [`firmware/TouchSense`](firmware/TouchSense) | 舊版單板韌體（藍牙）和接線，新 App 不支援 |

## 目前狀態

- App、韌體和通訊協定都在開發階段，還沒有正式版本，內容隨時會改。
- 做好的手套有四顆馬達和一個小螢幕。主圖和 App 裡的外型是下一版設計，還沒印出來。
- 尖銳物辨識用手套實拍的 25 張照片測過：14 張有尖銳物的認出 11 張，11 張沒有的都沒有誤報。還沒用真的刀測過。
- App 都在模擬器裡測過：大多接模擬手套，也接過真的手套。還沒在實體手機上完整測過。

## 授權與來源

- 程式碼採用 [MIT 授權](LICENSE)，從 [chen-yikai/TouchSense](https://github.com/chen-yikai/TouchSense) 發展而來。
- 辨識模型 `app/src/main/assets/sharp.onnx` 不在 MIT 範圍內。它由 [Ultralytics](https://github.com/ultralytics/ultralytics) 的 YOLOv8s-World 微調而來，適用 [AGPL-3.0](https://www.gnu.org/licenses/agpl-3.0.html)。
- 字型 Roboto Flex 採用 [SIL Open Font License 1.1](https://openfontlicense.org)。
