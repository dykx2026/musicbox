@echo off
chcp 65001 >nul
setlocal
call "%~dp0_env.bat"

set "SRC=%ROOT%\app"
set "PKG=com\dfy\rustplayer"
set "CORE=%ROOT%\core\target"
set "OUTA=%OUT%\apk"
set "JAVA_HOME=%JDK%"
set "PATH=%JDK%\bin;%PATH%"

echo [0/10] static audit
%PY% "%ROOT%\tools\check_java.py" "%ROOT%"
if errorlevel 1 goto :fail

echo [0b/10] rust core
call "%ROOT%\build_core.bat"
if errorlevel 1 goto :fail

echo [0c/10] unpack onnxruntime aar
if not exist "%ORT_DIR%\classes.jar" (
  if not exist "%ORT_AAR%" (
    echo [X] %ORT_AAR% missing - see models\README.md
    goto :fail
  )
  %PY% "%ROOT%\tools\unpack_aar.py" "%ORT_AAR%" "%ORT_DIR%"
  if errorlevel 1 goto :fail
)

if exist "%OUTA%" rmdir /s /q "%OUTA%"
mkdir "%OUTA%\classes"
mkdir "%OUTA%\dex"
mkdir "%OUTA%\gen"
mkdir "%OUTA%\lib\arm64-v8a"
mkdir "%OUTA%\lib\armeabi-v7a"

copy /y "%CORE%\aarch64-linux-android\release\libdfycore.so" "%OUTA%\lib\arm64-v8a\libdfycore.so" >nul
copy /y "%CORE%\armv7-linux-androideabi\release\libdfycore.so" "%OUTA%\lib\armeabi-v7a\libdfycore.so" >nul
copy /y "%ORT_DIR%\jni\arm64-v8a\libonnxruntime.so" "%OUTA%\lib\arm64-v8a\libonnxruntime.so" >nul
copy /y "%ORT_DIR%\jni\arm64-v8a\libonnxruntime4j_jni.so" "%OUTA%\lib\arm64-v8a\libonnxruntime4j_jni.so" >nul
copy /y "%ORT_DIR%\jni\armeabi-v7a\libonnxruntime.so" "%OUTA%\lib\armeabi-v7a\libonnxruntime.so" >nul
copy /y "%ORT_DIR%\jni\armeabi-v7a\libonnxruntime4j_jni.so" "%OUTA%\lib\armeabi-v7a\libonnxruntime4j_jni.so" >nul

echo [1/10] aapt2 compile
call "%BT%\aapt2.exe" compile --dir "%SRC%\res" -o "%OUTA%\res.zip"
if errorlevel 1 goto :fail

echo [2/10] aapt2 link
call "%BT%\aapt2.exe" link -o "%OUTA%\unsigned.apk" -I "%ANDROID_JAR%" ^
  --manifest "%SRC%\AndroidManifest.xml" ^
  -R "%OUTA%\res.zip" ^
  -A "%SRC%\assets" ^
  -0 onnx ^
  --java "%OUTA%\gen" ^
  --min-sdk-version 26 --target-sdk-version 34 ^
  --auto-add-overlay
if errorlevel 1 goto :fail

echo [3/10] javac
dir /b /s "%SRC%\java\*.java" > "%OUTA%\srcs.txt"
dir /b /s "%OUTA%\gen\%PKG%\*.java" >> "%OUTA%\srcs.txt"
"%JDK%\bin\javac.exe" -source 8 -target 8 -encoding UTF-8 -nowarn ^
  -cp "%ANDROID_JAR%;%LAMEJAR%;%ORT_DIR%\classes.jar" -d "%OUTA%\classes" ^
  @"%OUTA%\srcs.txt"
if errorlevel 1 goto :fail

echo [4/10] jar
"%JDK%\bin\jar.exe" cf "%OUTA%\classes.jar" -C "%OUTA%\classes" .
if errorlevel 1 goto :fail

echo [5/10] d8 dex
call "%BT%\d8.bat" --lib "%ANDROID_JAR%" --min-api 26 --release --output "%OUTA%\dex" ^
  "%OUTA%\classes.jar" "%LAMEJAR%" "%ORT_DIR%\classes.jar"
if errorlevel 1 goto :fail

echo [6/10] add classes.dex
%PY% "%ROOT%\tools\adddex.py" "%OUTA%\unsigned.apk" "%OUTA%\dex\classes.dex" "%OUTA%\withdex.apk"
if errorlevel 1 goto :fail

echo [7/10] add native libs
%PY% "%ROOT%\tools\addlib.py" "%OUTA%\withdex.apk" "%OUTA%\lib" "%OUTA%\withlib.apk"
if errorlevel 1 goto :fail

echo [8/10] zipalign
call "%BT%\zipalign.exe" -f -p 4 "%OUTA%\withlib.apk" "%OUTA%\aligned.apk"
if errorlevel 1 goto :fail

echo [9/10] sign
call "%BT%\apksigner.bat" sign --ks "%KS%" --ks-key-alias "%KEY_ALIAS%" ^
  --ks-pass "pass:%KS_PASS%" --key-pass "pass:%KEY_PASS%" ^
  --out "%OUT%\musicbox.apk" "%OUTA%\aligned.apk"
if errorlevel 1 goto :fail

call "%BT%\apksigner.bat" verify "%OUT%\musicbox.apk"
echo.
echo BUILD_OK
dir "%OUT%\musicbox.apk" | findstr apk
exit /b 0

:fail
echo BUILD_FAILED
exit /b 1
