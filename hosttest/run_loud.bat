@echo off
chcp 65001 >nul
setlocal
call "%~dp0..\_env.bat"
set "HT=%ROOT%\hosttest"
set "B=%HT%\build\loud"
if exist "%B%" rmdir /s /q "%B%"
mkdir "%B%"
"%JDK%\bin\javac.exe" -encoding UTF-8 -nowarn -d "%B%" ^
  "%ROOT%\app\java\com\dfy\rustplayer\Loudness.java" ^
  "%HT%\LoudTest.java"
if errorlevel 1 exit /b 1
"%JDK%\bin\java.exe" -Dfile.encoding=UTF-8 -cp "%B%" com.dfy.rustplayer.LoudTest
exit /b %errorlevel%
