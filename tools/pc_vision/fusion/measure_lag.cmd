@echo off
rem 量 ToF、熱像相對於相機的延遲。例：measure_lag.cmd D:\TouchSense\fusion\data\cover --write
rem Python 環境借用組員 yoyo_sharp_obj 的 .venv；從哪個資料夾執行都可以
chcp 65001 >nul
setlocal
set "PYTHONPATH=%~dp0..;%PYTHONPATH%"
"%~dp0..\..\..\..\yoyo_sharp_obj\.venv\Scripts\python.exe" -X utf8 -m fusion.measure_lag %*
