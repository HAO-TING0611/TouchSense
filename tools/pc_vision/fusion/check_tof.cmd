@echo off
rem ToF 平牆測試與逐區檢查。例：check_tof.cmd wall D:\TouchSense\fusion\data\wall --write
rem Python 環境借用組員 yoyo_sharp_obj 的 .venv；從哪個資料夾執行都可以
chcp 65001 >nul
setlocal
set "PYTHONPATH=%~dp0..;%PYTHONPATH%"
"%~dp0..\..\..\..\yoyo_sharp_obj\.venv\Scripts\python.exe" -X utf8 -m fusion.check_tof %*
