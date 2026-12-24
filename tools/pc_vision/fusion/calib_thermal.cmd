@echo off
rem 熱像對相機的校正。例：calib_thermal.cmd --from-dataset D:\TouchSense\fusion\data\cup_far --depth-mm 1500
rem 從哪個資料夾執行都可以
chcp 65001 >nul
setlocal
set "PYTHONPATH=%~dp0..;%PYTHONPATH%"
call "%~dp0..\py.cmd" -X utf8 -m fusion.calib_thermal %*
