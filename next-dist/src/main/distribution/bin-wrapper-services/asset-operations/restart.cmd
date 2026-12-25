@echo off
rem Copyright 2026 LightningPom contributors
rem SPDX-License-Identifier: Apache-2.0

rem Stable outer restart entry point. Mirrors restart.sh on Windows: stop the running release, then
rem start the one the TEXT `current` pointer names. The service definitions (WinSW outer XML via
rem run-current.cmd, and start.bat) all read that pointer at launch, so this script never hard-codes a version.
rem A zero exit means the restart was requested; the NEW process declares the upgrade outcome via
rem UpgradeOutcomeReporter. The asset-operations service's RestartHook calls this when no explicit command is configured.
setlocal EnableDelayedExpansion
set "ROOT=%~dp0.."

set "VERSION="
if exist "%ROOT%\current" set /p VERSION=<"%ROOT%\current"
if not defined VERSION (
  echo restart.cmd: no current version pointer under %ROOT% 1>&2
  exit /b 1
)
if not exist "%ROOT%\releases\%VERSION%\app\next-asset-operations.jar" (
  echo restart.cmd: current names %VERSION% but releases\%VERSION%\app\next-asset-operations.jar is missing 1>&2
  exit /b 1
)

set "SERVICE=lightningpom-asset-operations"
set "EXE=%ROOT%\bin\%SERVICE%.exe"
if exist "%EXE%" (
  rem WinSW service: stop/start lets the wrapper read the text pointer on the way up.
  "%EXE%" stop >nul 2>&1
  "%EXE%" start >nul 2>&1
  if errorlevel 1 ( echo restart.cmd: WinSW start failed 1>&2 & exit /b 1 )
) else (
  rem Bare process: stop is best-effort (may already be down); start.bat resolves current itself.
  call "%ROOT%\bin\stop.bat" >nul 2>&1
  call "%ROOT%\bin\start.bat" >nul 2>&1
  if errorlevel 1 ( echo restart.cmd: start.bat failed 1>&2 & exit /b 1 )
)
echo restart.cmd: restarted release %VERSION%
exit /b 0
