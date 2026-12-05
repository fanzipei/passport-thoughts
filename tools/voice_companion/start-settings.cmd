@echo off
setlocal
pushd "%~dp0\..\.."
if not exist "build\voice-companion-env\Scripts\python.exe" (
    echo Install the Windows companion dependencies first. See tools\voice_companion\README.md.
    pause
    exit /b 1
)
"build\voice-companion-env\Scripts\python.exe" "tools\voice_companion\settings.py"
