@echo off
chcp 65001 >nul
setlocal

set BASE=D:\Apps\_apkbuild
set RP=%BASE%\rustplayer
set PC=%RP%\pc
set JDK=%BASE%\jdk-17.0.13+11
set FF=D:\Apps\ffmpeg\bin
set OUTNAME=MusicBox

echo [1/5] jar 补 Class-Path（manifest 已放在 dist\META-INF 里）
if not exist "%PC%\dist\META-INF" mkdir "%PC%\dist\META-INF"
(echo Manifest-Version: 1.0&echo Main-Class: com.dfy.rustplayer.pc.PcApp&echo Class-Path: jump3r-1.0.5.jar json.jar ort-pc.jar)>"%PC%\dist\META-INF\MANIFEST.MF"
pushd "%PC%\dist"
"%JDK%\bin\jar.exe" ufm MusicBoxPc.jar META-INF\MANIFEST.MF
if errorlevel 1 goto :fail1
rmdir /s /q META-INF
popd

echo [2/5] 清掉旧的 app-image
if exist "%PC%\exe" rmdir /s /q "%PC%\exe"
mkdir "%PC%\exe"

echo [3/5] jpackage app-image
"%JDK%\bin\jpackage.exe" --type app-image --name %OUTNAME% --app-version 2.2 --vendor "dfy" --description "MusicBox PC" --input "%PC%\dist" --main-jar MusicBoxPc.jar --main-class com.dfy.rustplayer.pc.PcApp --dest "%PC%\exe"
if errorlevel 1 goto :fail

echo [4/5] 带上 ffmpeg
if not exist "%PC%\exe\%OUTNAME%\bin" mkdir "%PC%\exe\%OUTNAME%\bin"
copy /y "%FF%\ffmpeg.exe" "%PC%\exe\%OUTNAME%\bin\ffmpeg.exe" >nul
if errorlevel 1 goto :fail
copy /y "%FF%\ffprobe.exe" "%PC%\exe\%OUTNAME%\bin\ffprobe.exe" >nul
if not exist "%PC%\exe\%OUTNAME%\models" mkdir "%PC%\exe\%OUTNAME%\models"
copy /y "%RP%\models\UVR-MDX-NET-Voc_FT.onnx" "%PC%\exe\%OUTNAME%\models" >nul
copy /y "%RP%\models\UVR-MDX-NET-Inst_HQ_4.onnx" "%PC%\exe\%OUTNAME%\models" >nul

echo [5/5] 完成
echo   %PC%\exe\%OUTNAME%\%OUTNAME%.exe
exit /b 0

:fail1
popd
:fail
echo EXE_FAILED
exit /b 1
