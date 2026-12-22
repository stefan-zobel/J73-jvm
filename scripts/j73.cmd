@echo off
rem Starts the J73 command line tool from cmd.exe:  j73 run --profile j73-32 prog.jov
rem Runs j73.ps1 of the same directory, which describes what it needs.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0j73.ps1" %*
exit /b %ERRORLEVEL%
