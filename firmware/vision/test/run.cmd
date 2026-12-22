@echo off
rem 在電腦上測試 src\core（不需要開發板）。用法：test\run.cmd [測試向量資料夾]
setlocal
chcp 65001 >nul
set "GXX=g++"
where g++ >nul 2>nul || set "GXX=C:\Program Files\CodeBlocks\MinGW\bin\g++.exe"
if not "%GXX%"=="g++" set "PATH=C:\Program Files\CodeBlocks\MinGW\bin;%PATH%"
cd /d "%~dp0"
rem 兩塊板子的封包程式必須完全相同（Arduino 不能跨資料夾共用原始碼，所以各放一份）
for %%f in (protocol.h packet.h packet.cpp) do fc /b "..\src\core\%%f" "..\..\sensor\src\core\%%f" >nul || (echo 失敗：%%f 和 sensor\src\core 的不同，請改成一樣 & exit /b 1)
set "S=..\..\sensor\src\core"
"%GXX%" -std=c++14 -O1 -Wall -Wextra -static -o "%TEMP%\touchsense_vision_test.exe" test_relay.cpp ..\src\core\relay.cpp %S%\packet.cpp %S%\params.cpp %S%\sense.cpp %S%\vocab.cpp %S%\arbiter.cpp %S%\bench.cpp %S%\glove.cpp || exit /b 1
"%TEMP%\touchsense_vision_test.exe" %*
