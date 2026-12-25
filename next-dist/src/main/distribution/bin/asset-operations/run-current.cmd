@echo off
rem Copyright 2026 LightningPom contributors
rem SPDX-License-Identifier: Apache-2.0

rem WinSW launch wrapper. The upgrade executor maintains `current` as a TEXT version pointer, so the
rem service must resolve it at launch instead of assuming current\app is a junction. This wrapper does exactly
rem that and then runs java in the foreground, keeping WinSW in charge of the process (stop, restart, onfailure).
setlocal
set "ROOT=%~dp0.."
set "VERSION="
if exist "%ROOT%\current" set /p VERSION=<"%ROOT%\current"
if not defined VERSION (
  echo run-current.cmd: no current version pointer under %ROOT% 1>&2
  exit /b 1
)
set "JAR=%ROOT%\releases\%VERSION%\app\next-asset-operations.jar"
if not exist "%JAR%" (
  echo run-current.cmd: current names %VERSION% but %JAR% is missing 1>&2
  exit /b 1
)
java -jar "%JAR%" %*
exit /b %ERRORLEVEL%
