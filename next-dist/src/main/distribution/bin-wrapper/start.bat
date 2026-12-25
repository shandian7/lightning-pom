@echo off
rem Copyright 2026 LightningPom contributors
rem SPDX-License-Identifier: Apache-2.0

rem Windows launcher for serviceManager=none. Resolves current, starts java detached, writes run\agent.pid.
setlocal EnableDelayedExpansion
set "ROOT=%~dp0.."
set "RUN=%ROOT%\run"
set "LOGS=%ROOT%\logs"
if not exist "%RUN%" mkdir "%RUN%"
if not exist "%LOGS%" mkdir "%LOGS%"

set "JAR="
if exist "%ROOT%\current\app\next-agent.jar" set "JAR=%ROOT%\current\app\next-agent.jar"
if not defined JAR if exist "%ROOT%\current" (
  set /p VERSION=<"%ROOT%\current"
  if exist "%ROOT%\releases\!VERSION!\app\next-agent.jar" set "JAR=%ROOT%\releases\!VERSION!\app\next-agent.jar"
)
if not defined JAR (
  echo start.bat: no agent jar under %ROOT%\current or releases 1>&2
  exit /b 1
)

set "HAS_SERVER="
for %%A in (%*) do ( echo %%~A | findstr /B /I "--server=" >nul && set "HAS_SERVER=1" )
if not defined HAS_SERVER (
  echo start.bat: pass --server=^<full session URL^> and --name=^<machine^> 1>&2
  exit /b 1
)

if exist "%RUN%\agent.pid" (
  set /p OLD=<"%RUN%\agent.pid"
  tasklist /fi "PID eq !OLD!" | find "!OLD!" >nul && ( echo start.bat: already running as pid !OLD! & exit /b 1 )
)

start "" /b java -jar "%JAR%" %* >>"%LOGS%\agent.log" 2>&1
for /f "usebackq delims=" %%P in (`powershell -NoProfile -Command "(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -like '*next-agent.jar*' } | Select-Object -First 1).ProcessId"`) do set "PID=%%P"
if not defined PID (
  echo start.bat: started java but could not read its pid 1>&2
  exit /b 1
)
>"%RUN%\agent.pid" echo !PID!
echo agent started as pid !PID!, log: %LOGS%\agent.log
