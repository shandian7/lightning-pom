@echo off
rem Copyright 2026 LightningPom contributors
rem SPDX-License-Identifier: Apache-2.0

rem Point current at one installed release; Windows junction, no admin required.
set "ROOT=%~dp0.."
if "%~1"=="" ( echo usage: use-release.cmd ^<version^> & exit /b 2 )
if not exist "%ROOT%\releases\%~1" ( echo no such release: %~1 & exit /b 1 )
if exist "%ROOT%\current" ( rmdir /S /Q "%ROOT%\current" 2>nul || del /Q "%ROOT%\current" )
mklink /J "%ROOT%\current" "%ROOT%\releases\%~1" >nul || exit /b 1
echo current -^> releases\%~1
