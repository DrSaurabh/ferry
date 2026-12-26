@echo off
setlocal
title Ferry
rem Ferry 2.3 (design 11.1): installs Ferry from this drive into %LOCALAPPDATA%\Ferry and starts that copy.
rem setup_win.py takes the version that ferry-drive.json names. --no-pause: CI, no key press.
set "NOPAUSE="
if /i "%~1"=="--no-pause" set "NOPAUSE=1"
if exist "%~dp0Ferry\copy-not-finished.txt" goto notready
if not exist "%~dp0Ferry\ferry-drive.json" goto notready
if not exist "%~dp0Ferry\runtime\python.exe" goto notready
set "APP="
for /d %%D in ("%~dp0Ferry\app-*") do if exist "%%~fD\setup_win.py" set "APP=%%~fD"
if not defined APP goto notready
"%~dp0Ferry\runtime\python.exe" -I -B "%APP%\setup_win.py" --drive %*
set "RC=%errorlevel%"
if not "%RC%"=="0" if not defined NOPAUSE pause
exit /b %RC%
:notready
echo.
echo   Ferry isn't complete on this drive.
echo   On a PC with Ferry: open Settings, Put Ferry on a pen drive, and click Copy again.
echo.
if not defined NOPAUSE pause
exit /b 1
