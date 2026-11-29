@echo off
chcp 65001 >nul
cd /d "%~dp0"
set "ACTION=%~1"
if "%ACTION%"=="" set "ACTION=set"
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\ai-key.ps1" -Action %ACTION%
echo.
pause
