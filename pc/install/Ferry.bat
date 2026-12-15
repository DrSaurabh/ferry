@echo off
setlocal
title Ferry
rem Ferry 2.2 (design M207): installs Ferry into %LOCALAPPDATA%\Ferry and starts it. --no-pause: CI, no key press.
set "NOPAUSE="
if /i "%~1"=="--no-pause" set "NOPAUSE=1"
set "APP="
for /d %%D in ("%~dp0app-*") do set "APP=%%~fD"
if not defined APP goto nofiles
if not exist "%~dp0runtime\python.exe" goto nofiles
"%~dp0runtime\python.exe" -I "%APP%\setup_win.py" %*
set "RC=%errorlevel%"
if not "%RC%"=="0" if not defined NOPAUSE pause
exit /b %RC%
:nofiles
echo.
echo   Ferry files were not found next to Ferry.bat.
echo   If you opened the zip, extract it first: right-click the zip, then Extract All.
echo.
if not defined NOPAUSE pause
exit /b 1
