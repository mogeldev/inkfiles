@echo off
rem usage: codeload.cmd <url> <outfile>
setlocal
if "%~1"=="" exit /b 2
node "%~dp0codeload.mjs" "%~1" "%~2"
exit /b %errorlevel%
