@echo off
rem 不需要手套的測試：融合算法和校正工具用合成資料，錄製走假手套（一到兩分鐘）
rem 從哪個資料夾執行都可以
chcp 65001 >nul
setlocal
set "PYTHONPATH=%~dp0..;%PYTHONPATH%"
call "%~dp0..\py.cmd" -X utf8 -m unittest -v fusion.test_core fusion.test_io %*
