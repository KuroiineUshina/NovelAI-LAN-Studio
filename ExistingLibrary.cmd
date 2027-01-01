@echo off
cd /d "%~dp0"
python start_native.py --existing-library
if errorlevel 1 pause
