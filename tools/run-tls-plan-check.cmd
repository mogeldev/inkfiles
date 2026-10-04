@echo off
rem Runs the app's own TLS code against a real server, from a desktop JVM.
rem   tools\run-tls-plan-check.cmd <host> [port]
setlocal
set "ROOT=%~dp0.."
if not exist "%ROOT%\build\tlsplan" mkdir "%ROOT%\build\tlsplan"
"%ROOT%\tools\jdk17\bin\javac.exe" -nowarn -d "%ROOT%\build\tlsplan" "%ROOT%\app\src\main\java\com\dsh\inkfiles\dav\SslCompat.java" "%ROOT%\app\src\main\java\com\dsh\inkfiles\dav\TlsProbe.java" "%~dp0TlsPlanCheck.java"
if errorlevel 1 exit /b 1
"%ROOT%\tools\jdk17\bin\java.exe" -cp "%ROOT%\build\tlsplan" TlsPlanCheck %*
