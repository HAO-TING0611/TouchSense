@echo off
rem 棋盤格校正相機內參。例：calib_camera.cmd D:\TouchSense\fusion\data\chess --cols 9 --rows 6 --square-mm 25
rem Python 環境借用組員 yoyo_sharp_obj 的 .venv；從哪個資料夾執行都可以
chcp 65001 >nul
setlocal
set "PYTHONPATH=%~dp0..;%PYTHONPATH%"
"%~dp0..\..\..\..\yoyo_sharp_obj\.venv\Scripts\python.exe" -X utf8 -m fusion.calib_camera %*
