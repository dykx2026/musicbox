@echo off
chcp 65001 >nul
setlocal
call "%~dp0..\_env.bat"
set "HT=%ROOT%\hosttest"
set "CP=%HT%\lib\json.jar;%ANDROID_JAR%;%ROOT%\build\check\classes;%HT%"
"%JDK%\bin\javac.exe" -encoding UTF-8 -nowarn -cp "%CP%" -d "%HT%\build\real" "%HT%\RealLinkTest.java"
if errorlevel 1 exit /b 1
"%JDK%\bin\java.exe" -Dfile.encoding=UTF-8 -cp "%HT%\build\real;%CP%" RealLinkTest
exit /b %errorlevel%
