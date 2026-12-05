@echo off
rem ---------------------------------------------------------------------------
rem  Resolves build tool locations. Edit local.properties, not this file.
rem ---------------------------------------------------------------------------
set "ROOT=%~dp0"
if "%ROOT:~-1%"=="\" set "ROOT=%ROOT:~0,-1%"

if exist "%ROOT%\local.properties" (
  for /f "usebackq eol=# tokens=1,* delims==" %%a in ("%ROOT%\local.properties") do set "%%a=%%b"
)

if not defined JDK        set "JDK=%USERPROFILE%\android-jdk17"
if not defined BT         set "BT=%ROOT%\deps\build-tools"
if not defined ANDROID_JAR set "ANDROID_JAR=%ROOT%\deps\android.jar"
if not defined NDK        set "NDK=%ROOT%\deps\android-ndk-r26d"
if not defined LAMEJAR    set "LAMEJAR=%ROOT%\deps\jump3r-1.0.5.jar"
if not defined ORT_AAR    set "ORT_AAR=%ROOT%\deps\onnxruntime-android.aar"
if not defined ORT_DIR    set "ORT_DIR=%ROOT%\.cache\ort"
if not defined MINGW_BIN  set "MINGW_BIN=%ROOT%\deps\w64devkit\bin"
if not defined RUST_TC    set "RUST_TC=stable-x86_64-pc-windows-gnu"
if not defined KS         set "KS=%ROOT%\deps\release.keystore"
if not defined KS_PASS    set "KS_PASS=android"
if not defined KEY_PASS   set "KEY_PASS=android"
if not defined KEY_ALIAS  set "KEY_ALIAS=androiddebugkey"
if not defined PY         set "PY=python"
if not defined OUT        set "OUT=%ROOT%\build"
exit /b 0
