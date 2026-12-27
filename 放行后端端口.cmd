@echo off
setlocal
net session >nul 2>&1
if not "%errorlevel%"=="0" (
  echo Requesting administrator privileges...
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)
netsh advfirewall firewall delete rule name="MedRemind Backend 8080" >nul 2>&1
netsh advfirewall firewall add rule name="MedRemind Backend 8080" dir=in action=allow protocol=TCP localport=8080 profile=any
if %errorlevel% neq 0 (
  echo [FAILED] Could not add the firewall rule.
) else (
  echo [OK] Inbound TCP 8080 is allowed.
  echo Phone test: http://PC-LAN-IP:8080/actuator/health  (run ipconfig for the current IP)
)
echo.
pause
