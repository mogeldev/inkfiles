@echo off
rem Runs the app's BouncyCastle TLS transport against a real server, from a desktop JVM.
rem   tools\run-bc-tls-check.cmd <collection-url>
rem Set DAV_USER and DAV_PASSWORD to also exercise upload, download, move and delete.
setlocal
set "ROOT=%~dp0.."
set "BC=%ROOT%\tools\bc\bcprov-tls-1.60.jar"
if not exist "%BC%" call "%ROOT%\tools\strip-bc.cmd"
if not exist "%BC%" (
  echo [error] missing "%BC%"
  exit /b 1
)
if not exist "%ROOT%\build\bccheck" mkdir "%ROOT%\build\bccheck"
"%ROOT%\tools\jdk17\bin\javac.exe" -nowarn -encoding UTF-8 --release 8 -cp "%BC%" -sourcepath "%ROOT%\app\src\main\java" -d "%ROOT%\build\bccheck" "%~dp0BcTlsCheck.java"
if errorlevel 1 exit /b 1
"%ROOT%\tools\jdk17\bin\java.exe" -cp "%ROOT%\build\bccheck;%BC%" BcTlsCheck %*
