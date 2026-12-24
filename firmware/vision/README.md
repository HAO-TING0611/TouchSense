# 影像端韌體（感測頭 XIAO ESP32S3 Sense）

開 Wi-Fi，把相機影像送給手機（WebSocket 82），並在手機（WebSocket 81）與 DevKit（UART）之間轉送封包。不辨識、不判斷。協定見 `protocol/PROTOCOL.md`。手邊沒有手機時，用 `tools/pc_vision` 的電腦程式代替。

| 位置 | 內容 |
| --- | --- |
| `src/core/relay.*` | 轉送規則、心跳、相機設定檢查，不含 Arduino 函式，可以在電腦上測試 |
| `src/core/protocol.h`、`packet.*` | 和 `firmware/sensor/src/core` 完全相同的副本。Arduino 不能跨資料夾共用原始碼；改的時候兩邊一起改，測試會檢查 |
| `src/hal/` | 相機、Wi-Fi、兩個 WebSocket 伺服器、手機測試頁（HTTP 80） |
| `web/test.html` | 手機測試頁。改完要執行 `py -3 web/build.py` 產生 `src/hal/page.h`，忘記的話 `test\run.cmd` 會失敗 |
| `src/config.h` | 腳位、熱點預設值、相機方向 |

## 電腦測試

```
test\run.cmd
```

其中兩項把這裡的轉送核心和手套的判斷核心接在一起：「手機 → XIAO → 手套警示」，以及從手機測試馬達並讀回結果。

## 手機測試頁

手機連上手套的 Wi-Fi，用瀏覽器開 `http://192.168.4.1`，就能測感測器、震動、蜂鳴器、相機，也能找接觸不良。不用裝 App，電腦的瀏覽器也可以。DevKit 要燒 `sensor` 0.2.0 以上。

- 手套一次只服務一個連線。測試頁、App、`tools/pc_vision` 會互相取代，不要同時開。
- 手機可能會提示「這個 Wi-Fi 沒有網際網路」，選擇繼續使用。
- 開發時可以直接用電腦開 `web/test.html`，再輸入手套的位址。

## 編譯與燒錄

開發板選項：XIAO_ESP32S3、PSRAM = OPI PSRAM。函式庫：WebSockets（Markus Sattler）**2.7.2**。`net.cpp` 的 `OneClientServer` 用到它的內部成員，換版本前要先確認能編譯、斷線重連正常。

接 USB 之前先拔掉 JP2（麵包板版是 8 芯線第 2、3 芯共用的插頭）。接著 USB 時這個插頭帶 3.3 V，要包好，不能碰到別的金屬；拔掉 USB 之後再接回去。

XIAO 要接上 2.4 GHz 天線。沒有天線時訊號很弱，放在旁邊也會斷線。

## 第一次使用先改熱點密碼

預設密碼 `touchsense` 寫在公開的原始碼裡，任何人都查得到；知道密碼的人在附近就能看到相機畫面、改設定。燒錄之後：

1. 打開序列埠（115200），輸入 `appw 新密碼`（8 到 63 個字），再重新開機。
2. 手機 App 的「連線方式」填同一組密碼，按「用熱點連線」。

## 序列埠指令（115200）

| 指令 | 作用 |
| --- | --- |
| `all` | 檢查相機、Wi-Fi、和 DevKit 的連線，結果是 `@R 項目 PASS\|FAIL\|INFO 說明` |
| `stream on`、`stream off` | 影像也從 USB 送出，給電腦的測試面板用（不在這個倉庫） |
| `status` | 位址、手機與 DevKit 是否連上、相機幀率與掉包數 |
| `ssid 名稱`、`pw 密碼`，再 `mode sta` | 連到現有的 Wi-Fi。電腦不用換網路，適合開發 |
| `mode ap` | 回到自己開熱點（預設）：`TouchSense-XXXX`，位址 `192.168.4.1` |
| `appw 密碼` | 改熱點密碼（8 到 63 個字），重新開機後生效 |

連不上現有 Wi-Fi 時，15 秒後自動改開熱點。黃燈恆亮表示手機（或電腦）已連上控制連線，閃爍表示在等。

## 低電量

DevKit 還不會切斷 XIAO 的電源（麵包板版也沒有接那條線）。DevKit 回報電量階段一以上超過 2 秒時，XIAO 自己關掉相機與 Wi-Fi，只留心跳；電量恢復 5 秒後重新開機。

## 還沒確認的事

- 熱點頻道（固定在 6）在人多的地方夠不夠穩。
- 近距離（15 cm 以內）的影像清不清楚、連續送影像時 XIAO 的溫度。
