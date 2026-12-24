@echo off
rem 執行 Python。旁邊有 yoyo_sharp_obj 就用它的 .venv，沒有就用系統的 python（要裝的套件在 requirements.txt）
setlocal
set "PY=%~dp0..\..\..\yoyo_sharp_obj\.venv\Scripts\python.exe"
if not exist "%PY%" set "PY=python"
"%PY%" %*
