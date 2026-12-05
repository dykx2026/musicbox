@echo off
chcp 65001 >nul
rem ============================================================
rem  音乐盒 · 电脑版 启动
rem  用法：双击本文件；或把视频拖到本文件上
rem ============================================================
set HERE=%~dp0

set JAVA_EXE=D:\Apps\_apkbuild\jdk-17.0.13+11\bin\javaw.exe
if not exist "%JAVA_EXE%" set JAVA_EXE=javaw

if not defined FFMPEG_DIR set FFMPEG_DIR=D:\Apps\ffmpeg\bin

start "" "%JAVA_EXE%" -Djava.library.path="%HERE%dist" ^
  -cp "%HERE%dist\MusicBoxPc.jar;%HERE%dist\jump3r-1.0.5.jar;%HERE%dist\json.jar" ^
  com.dfy.rustplayer.pc.PcApp %*
