@echo off
rem Copyright 2026 LightningPom contributors
rem SPDX-License-Identifier: Apache-2.0

rem Windows launcher for serviceManager=none: stop the pid start.bat recorded.
setlocal
set "ROOT=%~dp0.."
set "PID_FILE=%ROOT%\run\asset-operations.pid"
if not exist "%PID_FILE%" ( echo stop.bat: not running ^(no pid file^) 1>&2 & exit /b 1 )
set /p PID=<"%PID_FILE%"
tasklist /fi "PID eq %PID%" | find "%PID%" >nul
if errorlevel 1 ( echo stop.bat: pid %PID% is already gone & del /Q "%PID_FILE%" & exit /b 0 )
taskkill /PID %PID% /T >nul
timeout /t 5 /nobreak >nul
tasklist /fi "PID eq %PID%" | find "%PID%" >nul
if not errorlevel 1 ( echo stop.bat: pid %PID% still up; use taskkill /F if needed 1>&2 & exit /b 1 )
del /Q "%PID_FILE%"
echo asset-operations stopped ^(pid %PID%^)
