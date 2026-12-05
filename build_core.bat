@echo off
chcp 65001 >nul
setlocal
call "%~dp0_env.bat"

set "PATH=%MINGW_BIN%;%PATH%"
set "CARGO=%USERPROFILE%\.cargo\bin\cargo.exe"

if not exist "%CARGO%" (
  echo [X] cargo not found at %CARGO%
  echo     install rustup first: https://rustup.rs
  exit /b 1
)

%PY% "%ROOT%\tools\gen_cargo_config.py" || goto fail

echo [core] adding android targets
rustup target add --toolchain %RUST_TC% aarch64-linux-android armv7-linux-androideabi x86_64-linux-android >nul 2>&1

cd /d "%ROOT%\core"
for %%T in (aarch64-linux-android armv7-linux-androideabi x86_64-linux-android) do (
  echo [core] building %%T
  "%CARGO%" +%RUST_TC% build --release --target %%T || goto fail
)
echo CORE_OK
exit /b 0

:fail
echo CORE_FAILED
exit /b 1
