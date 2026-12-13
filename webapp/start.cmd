@echo off
rem PennyWise Web launcher: starts the local static server, then opens the browser.
rem (Opening index.html directly does not work: browsers block ES modules on file://.)
cd /d "%~dp0"
start "PennyWise Web server" cmd /c "node serve.mjs"
timeout /t 1 /nobreak >nul
start "" "http://localhost:4173"
