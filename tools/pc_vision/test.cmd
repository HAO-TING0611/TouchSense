@echo off
rem 不需要手套的測試
chcp 65001 >nul
cd /d "%~dp0"
"..\..\..\yoyo_sharp_obj\.venv\Scripts\python.exe" -X utf8 -m unittest -v test_pc %*
