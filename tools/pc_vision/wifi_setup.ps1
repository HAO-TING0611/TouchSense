# 讓 XIAO 連到現有的 Wi-Fi。密碼在這裡輸入，只經 USB 寫進 XIAO（存在晶片裡，沒有加密），不會顯示或存檔
param([string]$Port = 'COM8')
[Console]::OutputEncoding = [Text.Encoding]::UTF8

$now = ''
foreach ($l in (netsh wlan show interfaces)) { if ($l -match '^\s*SSID\s*:\s*(.+?)\s*$') { $now = $Matches[1]; break } }
# 電腦開著行動熱點時多半是要連熱點，不給預設名稱，免得按 Enter 連到家裡的 Wi-Fi
$hotspot = [bool](Get-NetIPAddress -AddressFamily IPv4 -IPAddress 192.168.137.1 -ErrorAction SilentlyContinue)
$ssid = ''
while (-not $ssid) {
  if ($hotspot) { $ssid = Read-Host '電腦熱點的名稱（在行動熱點設定頁上）' }
  elseif ($now) { $ssid = Read-Host "Wi-Fi 名稱（要 2.4 GHz；直接按 Enter 用「$now」）"; if (-not $ssid) { $ssid = $now } }
  else { $ssid = Read-Host 'Wi-Fi 名稱（要 2.4 GHz）' }
}
$secret = Read-Host "「$ssid」的密碼（輸入時只顯示 *）" -AsSecureString
$pw = [Net.NetworkCredential]::new('', $secret).Password

function Open-Xiao {
  for ($i = 0; $i -lt 40; $i++) {
    try {
      $p = New-Object System.IO.Ports.SerialPort $Port, 115200
      $p.Encoding = [Text.UTF8Encoding]::new($false)
      $p.DtrEnable = $false; $p.RtsEnable = $false
      $p.Open()
      return $p
    } catch { Start-Sleep -Milliseconds 250 }
  }
  Write-Host "打不開 $Port。相機板的 USB 有插嗎？有沒有別的視窗正在用它？"
  exit 1
}

$s = Open-Xiao
foreach ($c in "ssid $ssid", "pw $pw", 'mode sta') { $s.Write("$c`n"); Start-Sleep -Milliseconds 300 }
$pw = $null
Start-Sleep -Milliseconds 500
try { $s.Close() } catch {}
Write-Host '已寫入，等相機板重新開機並連線（最多約 25 秒）…'
Start-Sleep -Seconds 2

$s = Open-Xiao
$buf = ''; $ok = $false; $next = 0
$w = [Diagnostics.Stopwatch]::StartNew()
while ($w.Elapsed.TotalSeconds -lt 25 -and -not $ok) {
  try {
    if ($w.Elapsed.TotalSeconds -ge $next) { $s.Write("status`n"); $next = $w.Elapsed.TotalSeconds + 2 }
    $buf += $s.ReadExisting()
  } catch { try { $s.Close() } catch {}; $s = Open-Xiao }
  if ($buf -match '已連到 .+') { $ok = $true; Write-Host $Matches[0].Trim() -ForegroundColor Green }
  elseif ($buf -match '熱點 TouchSense') { break }
  Start-Sleep -Milliseconds 100
}
try { $s.Close() } catch {}
if (-not $ok) { Write-Host '沒連上。檢查名稱和密碼、是不是 2.4 GHz，再執行一次。' -ForegroundColor Yellow; exit 1 }
