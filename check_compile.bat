@echo off
chcp 65001 >nul
setlocal
call "%~dp0_env.bat"

set "SRC=%ROOT%\app"
set "OUTB=%ROOT%\build\check"
set "PKG=com\dfy\rustplayer"
set "JAVA_HOME=%JDK%"
set "PATH=%JDK%\bin;%PATH%"

echo [0] static audit
%PY% "%ROOT%\tools\check_java.py" "%ROOT%"
if errorlevel 1 goto :fail

if not exist "%ORT_DIR%\classes.jar" (
  %PY% "%ROOT%\tools\unpack_aar.py" "%ORT_AAR%" "%ORT_DIR%"
)

if exist "%OUTB%" rmdir /s /q "%OUTB%"
mkdir "%OUTB%\classes"
mkdir "%OUTB%\gen"

echo [1] aapt2 compile
call "%BT%\aapt2.exe" compile --dir "%SRC%\res" -o "%OUTB%\res.zip"
if errorlevel 1 goto :fail

echo [2] aapt2 link
call "%BT%\aapt2.exe" link -o "%OUTB%\t.apk" -I "%ANDROID_JAR%" ^
  --manifest "%SRC%\AndroidManifest.xml" ^
  -R "%OUTB%\res.zip" ^
  --java "%OUTB%\gen" ^
  --min-sdk-version 26 --target-sdk-version 34 ^
  --auto-add-overlay
if errorlevel 1 goto :fail

echo [3] javac
dir /b /s "%SRC%\java\*.java" > "%OUTB%\srcs.txt"
dir /b /s "%OUTB%\gen\%PKG%\*.java" >> "%OUTB%\srcs.txt"
"%JDK%\bin\javac.exe" -source 8 -target 8 -encoding UTF-8 -nowarn ^
  -cp "%ANDROID_JAR%;%LAMEJAR%;%ORT_DIR%\classes.jar" -d "%OUTB%\classes" ^
  @"%OUTB%\srcs.txt"
if errorlevel 1 goto :fail

echo COMPILE_OK
exit /b 0

:fail
echo COMPILE_FAILED
exit /b 1
