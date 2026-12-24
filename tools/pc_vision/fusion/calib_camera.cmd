@echo off
rem 棋盤格校正相機內參。例：calib_camera.cmd D:\TouchSense\fusion\data\chess --cols 9 --rows 6 --square-mm 25
rem 從哪個資料夾執行都可以
chcp 65001 >nul
setlocal
set "PYTHONPATH=%~dp0..;%PYTHONPATH%"
call "%~dp0..\py.cmd" -X utf8 -m fusion.calib_camera %*
