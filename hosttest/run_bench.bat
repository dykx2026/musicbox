@echo off
chcp 65001 >nul
setlocal
set BASE=D:\Apps\_apkbuild
set RP=%BASE%\rustplayer
set JDK=%BASE%\jdk-17.0.13+11
set CP=%RP%\models\ort-pc.jar;%RP%\out\classes;%RP%\hosttest\build
if not exist "%RP%\hosttest\build" mkdir "%RP%\hosttest\build"
"%JDK%\bin\javac.exe" -encoding UTF-8 -nowarn -cp "%CP%" -d "%RP%\hosttest\build" "%RP%\hosttest\MdxBench.java"
if errorlevel 1 exit /b 1
"%JDK%\bin\java.exe" -Dfile.encoding=UTF-8 -Dthreads=%2 -cp "%CP%" com.dfy.rustplayer.MdxBench "%RP%\models\UVR-MDX-NET-Voc_FT.onnx" 7680 3072 1.021 %1
