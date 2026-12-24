# 融合工具：錄製與校正

相機、8×8 距離（ToF）、32×24 熱像三路資料的電腦端工具。這份說明只講「把資料收進來」和「校正」；融合的算法見 `ALGORITHM.md`。

```
record.cmd 192.168.4.1 --seconds 30 --name wall      錄一段資料
calib_camera.cmd  <資料集或照片資料夾>                 相機內參（棋盤格）
calib_thermal.cmd --from-dataset <資料集>             熱像對相機
check_tof.cmd wall|probe <資料集>                     ToF 平牆測試、逐區檢查
measure_lag.cmd <資料集>                              三路的相對延遲
test.cmd                                             不需要手套的測試（一到兩分鐘）
```

`.cmd` 從哪個資料夾執行都可以。不用 `.cmd` 的話，在 `tools\pc_vision` 底下執行 `python -X utf8 -m fusion.<工具名>`。Python 環境見[上一層的說明](../README.md)。每個工具加 `--help` 會列出全部參數。

## 東西放哪裡

| 路徑 | 內容 |
| --- | --- |
| `D:\TouchSense\fusion\data\<名稱>\` | 一個資料集：`meta.json`、`events.jsonl`、`rgb\*.jpg`（格式見 `dataset.py`） |
| `D:\TouchSense\fusion\calib.json` | 校正檔，所有工具和檢視器共用（欄位見 `calib.py`）。每次改寫前會留一份 `calib.json.bak` |
| `D:\TouchSense\fusion\thermal_points.csv` | 熱像校正用的對應點，會一直往後加 |

預設都放 D 槽。要換位置就設環境變數 `TOUCHSENSE_FUSION_DATA`。各工具也可以用 `--calib` 指定別的校正檔。

還沒校正的段落在校正檔裡是 `"nominal": true`，數字來自 CAD 和規格書。

## 工具

| 檔案 | 做什麼 |
| --- | --- |
| `live.py` | `LiveSource(位址)`：連上手套，把三路資料依收到的順序交出來。會自動要求距離和熱像串流、斷線重連 |
| `record.py` | 把 `LiveSource` 的資料寫成資料集，每秒印一次三路的幀率，結束時印統計和相機掉幀數 |
| `calib_camera.py` | 棋盤格求相機的 fx、fy、cx、cy、畸變，印 RMS 誤差和視角 |
| `calib_thermal.py` | 用對應點求熱像儀的角度（`--fit rotation`），或連焦距、主點一起求（`--fit all`） |
| `check_tof.py` | `wall`：ToF 讀值是垂直距離還是斜距。`probe`：哪幾區變了、三個感測器的變化各在畫面哪一邊 |
| `measure_lag.py` | 從「反覆蓋住感測頭」的資料集量 ToF、熱像比相機晚（或早）多久收到 |
| `test_io.py` | 以上全部的測試，加上假手套（`tools\fake_glove`）的規則 |
| `test_core.py` | 融合算法的測試（見 `ALGORITHM.md`） |

## 校正步驟（照順序做）

手套每個埠一次只服務一個用戶端。錄製或 `--live` 的時候，先關掉 App 和 `main.py`，不然會互相把對方擠掉。

位址：電腦連上手套熱點時是 `192.168.4.1`；XIAO 連到同一個 Wi-Fi 時是 `touchsense.local`。

### 1. 先確認三個感測器的方向

```
check_tof.cmd probe --live 192.168.4.1
```

前 2 秒不要擋住感測頭（當基準）。然後站在感測頭後面、順著它的視線看，把手從**左邊**伸進畫面。印出來的三行要都說「左」：

```
  ToF 變近 8 區，集中在畫面左（欄 0.5、列 3.5）
  相機的變化集中在畫面左（0.14, 0.52）
  熱像變熱的地方集中在畫面左（0.20, 0.50）
```

再從**上面**伸進來試一次。哪一個不對，就去改那個感測器在韌體裡的翻轉設定（距離、熱像在感測端，相機在 XIAO），改到三個一致為止。方向沒確認之前，後面的校正都沒有意義。

### 2. 相機：棋盤格

印一張棋盤格貼在硬板上（建議 10 × 7 格，也就是 9 × 6 個內角點），量一格的邊長。

```
record.cmd 192.168.4.1 --seconds 60 --name chess
calib_camera.cmd D:\TouchSense\fusion\data\chess --cols 9 --rows 6 --square-mm 25
```

錄的時候讓棋盤出現在畫面各處（四個角落都要到）、有近有遠、有傾斜；每個位置停一下，移動中的畫面會糊。也可以給一個放照片的資料夾。

看印出來的結果：可用畫面要 10 張以上，RMS 重投影誤差要在 1 px 以內。水平視角原本假設是 60°，校正後就知道實際值（手套的 OV5640 量到約 65°）。只想看結果不想寫檔，加 `--dry-run`。

### 3. 熱像：先遠點，再近點

手套固定在桌上不要動，移動一杯熱水。相機畫面裡不要有其他熱的東西（手、人、螢幕）。

遠點（1.5 m 以外，視差只有約半格，用來求角度）：

```
record.cmd 192.168.4.1 --seconds 60 --name cup_far
calib_thermal.cmd --from-dataset D:\TouchSense\fusion\data\cup_far --depth-mm 1500
```

杯子依序放到畫面裡 9 個位置（3 × 3，要到邊緣），每個位置停 2 秒以上。程式會找出熱點停住的每一段，開一個視窗：左邊是相機畫面，右邊的小圖是熱像，十字是它找到的熱點。在相機畫面裡點同一個熱源的中心；十字不在杯子上就按空白鍵跳過，按 `q` 結束。`--depth-mm` 填杯子離感測頭多遠，沿感測頭正前方的方向量（杯子偏在旁邊時，不是量到杯子的斜線距離）。

近點（30 cm，用來核對 CAD 的位置）：

```
record.cmd 192.168.4.1 --seconds 30 --name cup_near
calib_thermal.cmd --from-dataset D:\TouchSense\fusion\data\cup_near --depth-mm 300
```

點到的對應點會加到 `thermal_points.csv` 後面，每次擬合都用整個檔案。同一個資料集不要點兩次；要重來就刪掉那個檔或裡面的幾列。不給 `--depth-mm` 時用 ToF 中央 4×4 區的讀值，杯子不在畫面中央時那會是背景的距離，所以最好自己量。

看印出來的結果：

- RMS 殘差要在 0.5 格以內。每一點的殘差都會列出來，標了 `←` 的先檢查是不是點錯。
- 遠點準、近點不準：熱像儀的實際位置和 CAD 不同，或焦距不對。點數夠（9 點以上、有遠有近、散布到畫面邊緣）就改用 `--fit all`。
- 角度超過 15°：比較像方向設定錯了，回到步驟 1。
- `--fit all` 求出來的角度和主點要合起來看。在相機視野內，主點偏 1 格和轉 3° 的效果幾乎一樣，個別的數字不一定是真的安裝角度；對位的結果才是準的。

也可以自己準備 CSV（欄位 `u,v,depth_mm,x,y`）：`calib_thermal.cmd points.csv --fit rotation`。

### 4. ToF：平牆

```
record.cmd 192.168.4.1 --seconds 10 --name wall
check_tof.cmd wall D:\TouchSense\fusion\data\wall --write
```

感測頭正對一面平的牆，距離 30–100 cm，畫面裡不要有別的東西。四個角落的讀值和中央一樣就是垂直距離；角落大約是中央的 1.12 倍就是斜距。程式同時把 64 區擬合成平面，會告訴你牆歪了幾度。判斷不出來時不會寫檔。

接著拿一張卡片擋住某一區，確認它對到相機畫面的位置：

```
check_tof.cmd probe --live 192.168.4.1
```

印出來的「照校正檔……對到相機畫面 (u, v)」要和卡片在相機畫面裡的位置差不多。ToF 的位置用 CAD、角度當成和相機平行，這裡只檢查，不擬合。

### 5. 延遲

```
record.cmd 192.168.4.1 --seconds 60 --name cover
measure_lag.cmd D:\TouchSense\fusion\data\cover --write
```

對著 30–100 cm 外的牆或桌面，用手掌快速蓋住整個感測頭，停 2 秒，快速拿開，停 2 秒，重複 10 次。

結果以相機為基準：`latency_s` 的 `rgb` 是 0，`tof`、`thermal` 是「同一個動作，這一路比相機晚幾秒收到」。負的代表比相機早到（相機的 JPEG 走 Wi-Fi 比較慢，很可能是負的）。融合時把每一路「收到的時間」減掉它的 `latency_s`，三路就對齊了。這不是真正的取樣時間，只是三路之間的相對關係。

一次的誤差大約是半個取樣間隔（熱像 ±60–125 ms），所以要多做幾次；程式會印出平均值的誤差。

## 看結果

檢視器是 `view.py`，在 `tools\pc_vision` 底下執行：

```
python -X utf8 -m fusion.view D:\TouchSense\fusion\data\cup_near --calib D:\TouchSense\fusion\calib.json
python -X utf8 -m fusion.view <資料集> --mode overlay|thermal|depth|rgb --out out.mp4 --no-window
python -X utf8 -m fusion.view --live 192.168.4.1
python -X utf8 -m fusion.view --synth <情境>
```

校正前後各看一次同一個資料集，熱色有沒有貼到杯子上最直接。

## 要知道的事

- **只用假手套測過。** `live.py`、`record.py`、`check_tof.py --live` 是對 `tools\fake_glove` 測的（相機 10 幀/秒、距離和熱像各 5 幀/秒、畫面固定不變）。實機的幀率、Wi-Fi 的延遲抖動、斷線後的行為都還沒驗證。
- **校正工具只用合成資料測過。** 棋盤格是程式畫的、熱點是程式算的高斯、平牆和遮擋也是模擬的。實拍的棋盤偵測率、熱水杯的熱點找不找得準、蓋住時 ToF 回報的是近距離還是無效（兩種都處理了）、相機自動曝光對遮擋測試的影響，都要等實機。
- `calib_thermal.py --from-dataset` 的點選視窗沒有實際開過（測試裡用程式代替滑鼠）。
- MLX90640 一幀由兩個子頁組成，前後差約 63 ms（子頁 16 Hz）。延遲測試量到的是兩個子頁的中間值。
- 時間 `t` 和 `time.monotonic()` 在同一條時間軸上，但用 `perf_counter` 取值。這台電腦的 Python 3.12 上 `monotonic()` 一格是 15.6 ms，量延遲不夠細。
- `LiveSource` 預設在來不及處理時丟掉舊的相機幀，只留最新的（即時顯示要這樣才不會越來越慢）。錄製用 `keep_all=True`，每一幀都留。
- 距離和熱像串流是靠 STATUS 的 `stream_flags` 確認的：沒開就每 0.5 秒重送一次 STREAM_CTRL，和 App 的做法一樣。感測端沒有回應（收不到 STATUS）時要不到這兩路，`record` 結束時會提醒。
