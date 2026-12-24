@echo off
rem 熱像對相機的校正。例：calib_thermal.cmd --from-dataset D:\TouchSense\fusion\data\cup_far --depth-mm 1500
rem Python 環境借用組員 yoyo_sharp_obj 的 .venv；從哪個資料夾執行都可以
chcp 65001 >nul
setlocal
set "PYTHONPATH=%~dp0..;%PYTHONPATH%"
"%~dp0..\..\..\..\yoyo_sharp_obj\.venv\Scripts\python.exe" -X utf8 -m fusion.calib_thermal %*
