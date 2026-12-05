@echo off
chcp 65001 >nul
setlocal
call "%~dp0..\_env.bat"
set "HT=%ROOT%\hosttest"
set "CPX=%HT%\lib\json.jar;%ANDROID_JAR%"
set "B=%HT%\build\queue"
if exist "%B%" rmdir /s /q "%B%"
mkdir "%B%"
"%JDK%\bin\javac.exe" -encoding UTF-8 -nowarn -sourcepath "%ROOT%\app\java" -cp "%CPX%" -d "%B%" ^
  "%ROOT%\app\java\com\dfy\rustplayer\Track.java" ^
  "%HT%\QueueTest.java" >"%B%\j.log" 2>&1
if errorlevel 1 (
  type "%B%\j.log"
  echo QUEUE_TEST_FAILED
  exit /b 1
)
"%JDK%\bin\java.exe" -Dfile.encoding=UTF-8 -cp "%B%;%CPX%" QueueTest
if errorlevel 1 (
  echo QUEUE_TEST_FAILED
  exit /b 1
)
exit /b 0
