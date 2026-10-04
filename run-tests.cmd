@echo off
rem Runs the JVM test harness for the protocol layer (dav / core / fs) against a real
rem WebDAV server implemented with com.sun.net.httpserver. No Android needed.
setlocal
set "PC=%~dp0."
set "PC=%PC:~0,-1%"
set "SRC=%PC%\app\src\main\java"
set "OUT=%PC%\build\test-classes"
set "JDK=%PC%\tools\jdk17"

if not exist "%JDK%\bin\javac.exe" (
  echo [error] JDK not found at "%JDK%", run bootstrap\fetch-jdk.cmd
  exit /b 1
)
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%" 2>nul

set "BC=%PC%\tools\bc\bcprov-tls-1.60.jar"
if not exist "%BC%" call "%PC%\tools\strip-bc.cmd"
if not exist "%BC%" (
  echo [error] BouncyCastle not found at "%BC%"
  exit /b 1
)

rem The SMB backend is part of the protocol layer, so the harness needs the client and the
rem logging facade it talks to. Same three jars the app build links.
set "SMBJAR=%PC%\tools\jcifs\jcifs-ng-android.jar"
if not exist "%SMBJAR%" call "%PC%\tools\build-jcifs.cmd"
if not exist "%SMBJAR%" (
  echo [error] jcifs-ng not found at "%SMBJAR%"
  exit /b 1
)
set "SMBLIBS=%SMBJAR%;%PC%\third_party\slf4j\slf4j-api-1.7.36.jar;%PC%\third_party\slf4j\slf4j-nop-1.7.36.jar"

echo == compiling protocol layer + tests ==
"%JDK%\bin\javac.exe" -encoding UTF-8 --release 8 -nowarn -d "%OUT%" ^
  -classpath "%BC%;%SMBLIBS%" ^
  -sourcepath "%SRC%" ^
  "%PC%\tests\MiniDavTest.java" "%PC%\tests\SocketTransport.java" || exit /b 1

echo == running ==
"%JDK%\bin\java.exe" -cp "%OUT%;%BC%;%SMBLIBS%" MiniDavTest
exit /b %errorlevel%
