@echo off
chcp 65001 >nul
setlocal

rem ============================================================
rem  电脑版回归测试：合成一段带底噪的测试视频，转 6 种格式并逐项校验
rem ============================================================

set PC=%~dp0
set JDK=D:\Apps\_apkbuild\jdk-17.0.13+11
set FFMPEG=D:\Apps\ffmpeg\bin\ffmpeg.exe
set FFPROBE=D:\Apps\ffmpeg\bin\ffprobe.exe
set LAMEJAR=D:\Apps\_apkbuild\jump3r-1.0.5.jar
set WORK=%PC%test\work

if not exist "%FFMPEG%" (
  echo [x] 找不到 ffmpeg: %FFMPEG%
  exit /b 1
)

if exist "%WORK%" rmdir /s /q "%WORK%"
mkdir "%WORK%"

echo [1/3] 合成测试视频（12 秒 440Hz 正弦 + 粉红底噪，AAC 立体声）
"%FFMPEG%" -v error -y ^
  -f lavfi -i "color=c=0x223344:s=320x240:d=12" ^
  -f lavfi -i "sine=frequency=440:sample_rate=44100:duration=12" ^
  -f lavfi -i "anoisesrc=duration=12:color=pink:amplitude=0.02:sample_rate=44100" ^
  -filter_complex "[1:a][2:a]amerge=inputs=2[a]" ^
  -map 0:v -map "[a]" -c:v libx264 -preset ultrafast -pix_fmt yuv420p ^
  -c:a aac -b:a 128k -ac 2 -t 12 "%WORK%\src.mp4"
if errorlevel 1 (
  echo [x] 测试视频生成失败
  exit /b 1
)

echo [2/3] 编译测试类
if not exist "%WORK%\cls" mkdir "%WORK%\cls"
"%JDK%\bin\javac.exe" -encoding UTF-8 -d "%WORK%\cls" ^
  -cp "%PC%dist\MusicBoxPc.jar;%LAMEJAR%" "%PC%test\PcConvTest.java"
if errorlevel 1 (
  echo [x] 测试类编译失败
  exit /b 1
)

echo [3/3] 跑测试
"%JDK%\bin\java.exe" -Djava.library.path="%PC%dist" ^
  -cp "%WORK%\cls;%PC%dist\MusicBoxPc.jar;%LAMEJAR%" ^
  -DFFMPEG_DIR=D:\Apps\ffmpeg\bin ^
  PcConvTest "%WORK%\src.mp4" "%WORK%\out"
exit /b %errorlevel%
