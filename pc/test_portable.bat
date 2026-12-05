@echo off
chcp 65001 >nul
setlocal

set PC=D:\Apps\_apkbuild\rustplayer\pc
set EX=%PC%\exe\MusicBox
set JDK=D:\Apps\_apkbuild\jdk-17.0.13+11

rem 用系统 JDK 跑，classpath 只指向 app-image 里的 jar，
rem 环境变量 FFMPEG_DIR 故意不设，验证程序自己能找到便携版 ffmpeg / dll
set FFMPEG_DIR=

"%JDK%\bin\java.exe" -cp "%EX%\app\MusicBoxPc.jar;%EX%\app\jump3r-1.0.5.jar;%PC%\test\work\cls" ^
  PcConvTest "%PC%\test\work\src.mp4" "%PC%\test\work\out_exe"
exit /b %errorlevel%
