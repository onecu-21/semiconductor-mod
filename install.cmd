@echo off
rem Installs the latest chipc release into %USERPROFILE%\chipc (override with CHIPC_DIR).
setlocal
set "repo=onecu-21/semiconductor-mod"
set "file=chipc-x86_64-pc-windows-msvc.zip"
set "url=https://github.com/%repo%/releases/latest/download/%file%"
if not defined CHIPC_DIR set "CHIPC_DIR=%USERPROFILE%\chipc"
set "tmpdir=%TEMP%\chipc-install-%RANDOM%%RANDOM%"
mkdir "%tmpdir%" || exit /b 1

"%SystemRoot%\System32\curl.exe" -fsSL "%url%" -o "%tmpdir%\%file%" || goto :fail
"%SystemRoot%\System32\curl.exe" -fsSL "%url%.sha256" -o "%tmpdir%\sum" || goto :fail
set "expected="
for /f "usebackq tokens=1" %%h in ("%tmpdir%\sum") do set "expected=%%h"
set "actual="
for /f "skip=1 delims=" %%h in ('certutil -hashfile "%tmpdir%\%file%" SHA256') do if not defined actual set "actual=%%h"
set "actual=%actual: =%"
if /i not "%actual%"=="%expected%" (
    echo chipc: checksum mismatch 1>&2
    goto :fail
)

if not exist "%CHIPC_DIR%" mkdir "%CHIPC_DIR%" || goto :fail
"%SystemRoot%\System32\tar.exe" -xf "%tmpdir%\%file%" -C "%CHIPC_DIR%" || goto :fail
rmdir /s /q "%tmpdir%"
echo installed %CHIPC_DIR%\chipc.exe
echo To run it as "chipc", add %CHIPC_DIR% to your PATH.
exit /b 0

:fail
rmdir /s /q "%tmpdir%"
exit /b 1
