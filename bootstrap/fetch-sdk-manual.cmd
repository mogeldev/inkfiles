@echo off
rem Manual Android SDK fetch: google's sdkmanager cannot do TLS in this environment,
rem so we resolve package archives straight out of repository2-3.xml and unpack them.
setlocal enabledelayedexpansion
set "PC=%~dp0.."
set "SDK=%PC%\tools\android-sdk"
set "DL=%PC%\tools\downloads"
if not exist "%DL%" mkdir "%DL%"
if not exist "%SDK%" mkdir "%SDK%"

set "REPO=%DL%\repository2-3.xml"
set "REPO2=%DL%\repository2-1.xml"
if not exist "%REPO%" (
  echo resolving google repository manifest ...
  call "%~dp0codeload.cmd" "https://dl.google.com/android/repository/repository2-3.xml" "%REPO%" || exit /b 1
)
if not exist "%REPO2%" (
  call "%~dp0codeload.cmd" "https://dl.google.com/android/repository/repository2-1.xml" "%REPO2%"
)

set "PKGS=%~1"
if "%PKGS%"=="" set "PKGS=platforms;android-19 build-tools;33.0.2 platform-tools"

echo %PKGS% > "%DL%\wanted.txt"
node "%~dp0fetch-sdk-packages.mjs" "%REPO%" "%SDK%" "%DL%" %PKGS% || exit /b 1

echo ---- verify ----
if exist "%SDK%\platforms\android-19\android.jar" (echo OK android.jar 19) else (echo MISSING android.jar 19)
if exist "%SDK%\build-tools\33.0.2\aapt2.exe" (echo OK build-tools 33.0.2) else (echo MISSING build-tools 33.0.2)
if exist "%SDK%\platform-tools\adb.exe" (echo OK platform-tools) else (echo no adb ^(optional^))
exit /b 0
