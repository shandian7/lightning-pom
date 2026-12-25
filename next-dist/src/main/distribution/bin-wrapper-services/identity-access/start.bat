@echo off
rem Copyright 2026 LightningPom contributors
rem SPDX-License-Identifier: Apache-2.0

rem Windows launcher for serviceManager=none. Resolves current, starts java detached, writes run\identity-access.pid.
setlocal EnableDelayedExpansion
set "ROOT=%~dp0.."
set "RUN=%ROOT%\run"
set "LOGS=%ROOT%\logs"
if not exist "%RUN%" mkdir "%RUN%"
if not exist "%LOGS%" mkdir "%LOGS%"

set "JAR="
if exist "%ROOT%\current\app\next-identity-access.jar" set "JAR=%ROOT%\current\app\next-identity-access.jar"
if not defined JAR if exist "%ROOT%\current" (
  set /p VERSION=<"%ROOT%\current"
  if exist "%ROOT%\releases\!VERSION!\app\next-identity-access.jar" set "JAR=%ROOT%\releases\!VERSION!\app\next-identity-access.jar"
)
if not defined JAR (
  echo start.bat: no next-identity-access jar under %ROOT%\current or releases 1>&2
  exit /b 1
)


if exist "%RUN%\identity-access.pid" (
  set /p OLD=<"%RUN%\identity-access.pid"
  tasklist /fi "PID eq !OLD!" | find "!OLD!" >nul && ( echo start.bat: already running as pid !OLD! & exit /b 1 )
)

start "" /b java -jar "%JAR%" %* >>"%LOGS%\identity-access.log" 2>&1
for /f "usebackq delims=" %%P in (`powershell -NoProfile -Command "(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -like '*next-identity-access.jar*' } | Select-Object -First 1).ProcessId"`) do set "PID=%%P"
if not defined PID (
  echo start.bat: started java but could not read its pid 1>&2
  exit /b 1
)
>"%RUN%\identity-access.pid" echo !PID!
echo identity-access started as pid !PID!, log: %LOGS%\identity-access.log
