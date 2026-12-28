@echo off
setlocal
title Ferry
rem Ferry 2.3 (design 11.2): runs Ferry from this drive. Nothing is installed and nothing is left on this PC but the
rem files sent to it. portable.py starts the version that ferry-drive.json names. --no-pause: CI, no key press.
set "NOPAUSE="
if /i "%~1"=="--no-pause" set "NOPAUSE=1"
if exist "%~dp0Ferry\copy-not-finished.txt" goto notready
if not exist "%~dp0Ferry\ferry-drive.json" goto notready
if not exist "%~dp0Ferry\runtime\pythonw.exe" goto notready
set "APP="
for /d %%D in ("%~dp0Ferry\app-*") do if exist "%%~fD\portable.py" set "APP=%%~fD"
if not defined APP goto notready
start "" /d "%SystemRoot%" "%~dp0Ferry\runtime\pythonw.exe" -I -B "%APP%\portable.py"
exit /b 0
:notready
echo.
echo   Ferry isn't complete on this drive.
echo   On a PC with Ferry: open Settings, Put Ferry on a pen drive, and click Copy again.
echo.
if not defined NOPAUSE pause
exit /b 1
