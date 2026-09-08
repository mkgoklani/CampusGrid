@echo off
setlocal
cd /d "%~dp0"
if exist "%~dp0agent.bat" (
    call "%~dp0agent.bat" %*
) else (
    echo [ERROR] agent.bat not found in: %~dp0
    pause
)
