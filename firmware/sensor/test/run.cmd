@echo off
rem 在電腦上測試 src\core（不需要開發板）。用法：test\run.cmd [測試向量資料夾]
setlocal
chcp 65001 >nul
set "GXX=g++"
where g++ >nul 2>nul || set "GXX=C:\Program Files\CodeBlocks\MinGW\bin\g++.exe"
if not "%GXX%"=="g++" set "PATH=C:\Program Files\CodeBlocks\MinGW\bin;%PATH%"
cd /d "%~dp0"
"%GXX%" -std=c++14 -O1 -Wall -Wextra -static -o "%TEMP%\touchsense_test.exe" test_core.cpp ..\src\core\packet.cpp ..\src\core\params.cpp ..\src\core\sense.cpp ..\src\core\vocab.cpp ..\src\core\arbiter.cpp ..\src\core\bench.cpp ..\src\core\glove.cpp || exit /b 1
"%TEMP%\touchsense_test.exe" %*
