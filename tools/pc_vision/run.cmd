@echo off
rem 電腦代替手機做尖銳物辨識。Python 環境借用組員 yoyo_sharp_obj 的 .venv
chcp 65001 >nul
"%~dp0..\..\..\yoyo_sharp_obj\.venv\Scripts\python.exe" "%~dp0main.py" %*
