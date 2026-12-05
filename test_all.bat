@echo off
chcp 65001 >nul
setlocal
call "%~dp0_env.bat"

rem One-shot PC-side test suite. No phone, no install.
set FAILED=0
set "LOG=%TEMP%\mb_test_%RANDOM%.txt"
set "LOG2=%TEMP%\mb_mat_%RANDOM%.txt"
set "HT=%ROOT%\hosttest"

echo.
echo ============ 1/8 Rust core + denoise tests ============
set "PATH=%MINGW_BIN%;%PATH%"
cd /d "%ROOT%\core"
%PY% "%ROOT%\tools\gen_cargo_config.py" >nul
cargo +%RUST_TC% test --release --target x86_64-pc-windows-gnu > "%LOG%" 2>&1
if errorlevel 1 set FAILED=1
findstr /c:"test result" /c:"FAILED" /c:"panicked" "%LOG%"
type "%LOG%" | findstr /c:"error" /c:"warning: unused"

cd /d "%HT%"
cargo +%RUST_TC% test --release --target x86_64-pc-windows-gnu -- --test-threads=4 > "%LOG%" 2>&1
if errorlevel 1 set FAILED=1
findstr /c:"test result" /c:"FAILED" /c:"panicked" "%LOG%"

echo.
echo ============ 2/8 loudness (BS.1770 + true peak) ============
call "%HT%\run_loud.bat" > "%LOG%" 2>&1
if errorlevel 1 set FAILED=1
findstr /c:"[OK]" /c:"[FAIL]" /c:"LOUD_" "%LOG%"

echo.
echo ============ 3/8 Java static audit ============
%PY% "%ROOT%\tools\check_java.py" "%ROOT%" > "%LOG%" 2>&1
if errorlevel 1 set FAILED=1
type "%LOG%"

echo.
echo ============ 4/8 queue index + track locate ============
call "%HT%\run_queue.bat" > "%LOG%" 2>&1
if errorlevel 1 set FAILED=1
findstr /c:"PASS" /c:"FAIL" /c:"passed" /c:"QUEUE_TEST_FAILED" "%LOG%"

echo.
echo ============ 5/8 error-message translation ============
call "%HT%\run_explain.bat" > "%LOG%" 2>&1
if errorlevel 1 set FAILED=1
findstr /c:"PASS" /c:"FAIL" /c:"passed" /c:"EXPLAIN_TEST_FAILED" "%LOG%"

echo.
echo ============ 6/8 file-header format sniffing ============
call "%HT%\run_sniff.bat" > "%LOG%" 2>&1
if errorlevel 1 set FAILED=1
findstr /c:"PASS" /c:"FAIL" /c:"passed" /c:"SNIFF_TEST_FAILED" "%LOG%"

echo.
echo ============ 7/8 compile all sources, then online source tests ============
rem run_nettest and run_matrix both read build\check\classes, so compile first;
rem otherwise they silently test stale bytecode and report a fake green.
call "%ROOT%\check_compile.bat" > "%LOG%" 2>&1
if errorlevel 1 set FAILED=1
call "%HT%\run_nettest.bat" > "%LOG%" 2>&1
if errorlevel 1 set FAILED=1
findstr /c:"[PASS]" /c:"[FAIL]" /c:"NETTEST" /c:"pass" "%LOG%"

echo.
echo ============ 8/8 full link matrix ============
call "%HT%\run_matrix.bat" > "%LOG2%" 2>&1
if errorlevel 1 set FAILED=1
findstr /c:"[PASS]" /c:"[FAIL]" /c:"LINKMATRIX" "%LOG2%"

if exist "%LOG%" del "%LOG%"
if exist "%LOG2%" del "%LOG2%"

echo.
if "%FAILED%"=="1" (
  echo ============ TESTS_FAILED ============
  exit /b 1
)
echo ============ ALL_TESTS_OK ============
exit /b 0
