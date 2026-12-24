@echo off
rem 錄下手套的相機、ToF、熱像。例：record.cmd 192.168.4.1 --seconds 30 --name wall
rem 從哪個資料夾執行都可以
chcp 65001 >nul
setlocal
set "PYTHONPATH=%~dp0..;%PYTHONPATH%"
call "%~dp0..\py.cmd" -X utf8 -m fusion.record %*
