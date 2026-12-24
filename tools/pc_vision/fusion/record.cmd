@echo off
rem 錄下手套的相機、ToF、熱像。例：record.cmd 192.168.4.1 --seconds 30 --name wall
rem Python 環境借用組員 yoyo_sharp_obj 的 .venv；從哪個資料夾執行都可以
chcp 65001 >nul
setlocal
set "PYTHONPATH=%~dp0..;%PYTHONPATH%"
"%~dp0..\..\..\..\yoyo_sharp_obj\.venv\Scripts\python.exe" -X utf8 -m fusion.record %*
