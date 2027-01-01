@echo off
cd /d "%~dp0"
python start_native.py
if errorlevel 1 pause
