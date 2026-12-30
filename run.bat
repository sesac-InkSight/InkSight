@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\run-windows.ps1" -Mode Local %*
if errorlevel 1 (
  pause
  exit /b 1
)
