@echo off
chcp 65001 >nul
setlocal
call "%~dp0..\_env.bat"
set "HT=%ROOT%\hosttest"
set "CPX=%ANDROID_JAR%;%HT%\lib\json.jar"
set "B=%HT%\build\explain"
if exist "%B%" rmdir /s /q "%B%"
mkdir "%B%"
"%JDK%\bin\javac.exe" -encoding UTF-8 -nowarn -sourcepath "%ROOT%\app\java" -cp "%CPX%" -d "%B%" ^
  "%ROOT%\app\java\com\dfy\rustplayer\NetSource.java" ^
  "%HT%\ExplainTest.java"
if errorlevel 1 goto :fail
"%JDK%\bin\java.exe" -Dfile.encoding=UTF-8 -cp "%B%;%CPX%" ExplainTest
if errorlevel 1 goto :fail
exit /b 0
:fail
echo EXPLAIN_TEST_FAILED
exit /b 1
