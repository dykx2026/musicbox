@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion

rem ============================================================
rem  音乐盒 · 电脑版 构建脚本
rem  产出：pc\dist\MusicBoxPc.jar + dfycore.dll + jump3r jar
rem  依赖：JDK17、jump3r-1.0.5.jar、rustup(gnu 工具链)、w64devkit
rem ============================================================

set BASE=D:\Apps\_apkbuild
set RP=%BASE%\rustplayer
set PC=%RP%\pc
set JDK=%BASE%\jdk-17.0.13+11
set LAMEJAR=%BASE%\jump3r-1.0.5.jar
set JSONJAR=%PC%\lib\json.jar
set ORTJAR=%RP%\models\ort-pc.jar
set MDXDIR=%RP%\models
set MINGW=%BASE%\_tools\w64devkit\bin
set CARGO=%USERPROFILE%\.cargo\bin\cargo.exe

set JAVA_HOME=%JDK%
set PATH=%JDK%\bin;%PATH%

if not exist "%JSONJAR%" (
  echo [x] 找不到 json.jar: %JSONJAR%
  exit /b 1
)

if not exist "%LAMEJAR%" (
  echo [x] 找不到 jump3r: %LAMEJAR%
  exit /b 1
)

echo [1/4] 编译 Rust 核心为 Windows DLL (windows-gnu)
set "PATH=%MINGW%;%PATH%"
pushd "%RP%\core"
"%CARGO%" +stable-x86_64-pc-windows-gnu build --release --target x86_64-pc-windows-gnu
set RC=%errorlevel%
popd
if not "%RC%"=="0" (
  echo [x] Rust 核心编译失败
  exit /b 1
)

set DLL=%RP%\core\target\x86_64-pc-windows-gnu\release\dfycore.dll
if not exist "%DLL%" (
  echo [x] 没找到 DLL: %DLL%
  exit /b 1
)

echo [2/4] 清理旧产物
if exist "%PC%\classes" rmdir /s /q "%PC%\classes"
if exist "%PC%\dist" rmdir /s /q "%PC%\dist"
mkdir "%PC%\classes"
mkdir "%PC%\dist"

echo [3/4] javac
set SRCS=%PC%\out_srcs.txt
if exist "%SRCS%" del "%SRCS%"
for /r "%PC%\src" %%f in (*.java) do echo %%f>>"%SRCS%"

javac -encoding UTF-8 -d "%PC%\classes" -cp "%LAMEJAR%;%JSONJAR%;%ORTJAR%" @"%SRCS%"
if errorlevel 1 (
  echo [x] javac 失败
  exit /b 1
)

copy /y "%LAMEJAR%" "%PC%\dist\jump3r-1.0.5.jar" >nul
copy /y "%JSONJAR%" "%PC%\dist\json.jar" >nul
copy /y "%ORTJAR%" "%PC%\dist\ort-pc.jar" >nul
if not exist "%PC%\dist\models" mklink /J "%PC%\dist\models" "%MDXDIR%" >nul
copy /y "%DLL%" "%PC%\dist\dfycore.dll" >nul

echo [4/4] 打包 jar
pushd "%PC%\classes"
jar --create --file "%PC%\dist\MusicBoxPc.jar" --main-class com.dfy.rustplayer.pc.PcApp .
set RC=%errorlevel%
popd
if not "%RC%"=="0" (
  echo [x] jar 打包失败
  exit /b 1
)

del "%SRCS%" >nul 2>&1

echo.
echo BUILD_OK
echo   %PC%\dist\MusicBoxPc.jar
echo   %PC%\dist\dfycore.dll
echo   %PC%\dist\jump3r-1.0.5.jar
exit /b 0
