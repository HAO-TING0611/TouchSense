@echo off
rem 電腦代替手機做尖銳物辨識
chcp 65001 >nul
call "%~dp0py.cmd" "%~dp0main.py" %*
