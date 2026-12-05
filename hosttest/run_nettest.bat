@echo off
chcp 65001 >nul
setlocal
call "%~dp0..\_env.bat"
set "HT=%ROOT%\hosttest"
rem classpath order matters: json.jar MUST come before android.jar, otherwise
rem org.json resolves to the android stub and throws RuntimeException("Stub!").
set "CP=%HT%\lib\json.jar;%ANDROID_JAR%;%ROOT%\build\check\classes;%HT%"
if not exist "%ROOT%\build\check\classes\com\dfy\rustplayer\NetSource.class" (
  echo [X] NetSource.class not found, run check_compile.bat first
  exit /b 1
)
"%JDK%\bin\javac.exe" -encoding UTF-8 -nowarn -cp "%CP%" -d "%HT%\build\net" "%HT%\NetTest.java" "%HT%\NetParseTest.java"
if errorlevel 1 (
  echo NETTEST_COMPILE_FAILED
  exit /b 1
)
"%JDK%\bin\java.exe" -Dfile.encoding=UTF-8 -cp "%HT%\build\net;%CP%" NetTest
set RC=%errorlevel%
echo.
"%JDK%\bin\java.exe" -Dfile.encoding=UTF-8 -cp "%HT%\build\net;%CP%" NetParseTest
if errorlevel 1 set RC=1
exit /b %RC%
