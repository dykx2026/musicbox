@echo off
chcp 65001 >nul
setlocal
call "%~dp0..\_env.bat"
set "HT=%ROOT%\hosttest"
rem uses build\check\classes produced by check_compile.bat
set "CP=%HT%\lib\json.jar;%ANDROID_JAR%;%ROOT%\build\check\classes"
"%JDK%\bin\javac.exe" -encoding UTF-8 -nowarn -cp "%CP%" -d "%HT%\build\matrix" "%HT%\LinkMatrixTest.java"
if errorlevel 1 exit /b 1
"%JDK%\bin\java.exe" -Dfile.encoding=UTF-8 -cp "%HT%\build\matrix;%CP%" LinkMatrixTest
exit /b %errorlevel%
