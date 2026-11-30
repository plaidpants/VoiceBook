@echo off
powershell -ExecutionPolicy Bypass -File "%~dp0commit.ps1" %*
if "%~1"=="" pause
