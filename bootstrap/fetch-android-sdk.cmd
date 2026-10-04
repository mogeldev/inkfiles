@echo off
rem Bootstrap an Android SDK (cmdline-tools + platform-19 + build-tools + platform-tools)
rem Downloads use codeload.cmd (Node.js) because Windows schannel TLS is unavailable here.
setlocal
set "PC=%~dp0.."
set "SDK=%PC%\tools\android-sdk"
set "DL=%PC%\tools\downloads"
if not exist "%DL%" mkdir "%DL%"
if not exist "%SDK%" mkdir "%SDK%"

set "CLT=%DL%\commandlinetools-win.zip"
if not exist "%CLT%" (
  echo [1/3] downloading Android command-line tools ...
  call "%~dp0codeload.cmd" "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip" "%CLT%" || exit /b 1
) else (
  echo [1/3] command-line tools zip already present
)

set "CLTDIR=%SDK%\cmdline-tools\latest"
if not exist "%CLTDIR%\bin\sdkmanager.bat" (
  echo [2/3] extracting command-line tools ...
  if exist "%SDK%\cmdline-tools\_tmp" rmdir /s /q "%SDK%\cmdline-tools\_tmp"
  mkdir "%SDK%\cmdline-tools\_tmp"
  tar -xf "%CLT%" -C "%SDK%\cmdline-tools\_tmp" || exit /b 1
  if not exist "%SDK%\cmdline-tools" mkdir "%SDK%\cmdline-tools"
  if exist "%CLTDIR%" rmdir /s /q "%CLTDIR%"
  move "%SDK%\cmdline-tools\_tmp\cmdline-tools" "%CLTDIR%" >nul || exit /b 1
  rmdir /s /q "%SDK%\cmdline-tools\_tmp"
) else (
  echo [2/3] command-line tools already extracted
)

echo [3/3] installing platform-19, build-tools;34.0.0, platform-tools ...
set "SDKM=%CLTDIR%\bin\sdkmanager.bat"
call "%SDKM%" --sdk_root="%SDK%" --licenses < NUL > "%DL%\sdk-licenses.log" 2>&1
call "%SDKM%" --sdk_root="%SDK%" "platforms;android-19" "build-tools;34.0.0" "platform-tools"
if errorlevel 1 (
  echo sdkmanager failed, trying build-tools;33.0.2 ...
  call "%SDKM%" --sdk_root="%SDK%" "platforms;android-19" "build-tools;33.0.2"
)
echo ---- installed ----
if exist "%SDK%\platforms\android-19\android.jar" (echo OK android.jar) else (echo MISSING android.jar)
if exist "%SDK%\build-tools\34.0.0\aapt2.exe" (echo OK aapt2 34.0.0)
if exist "%SDK%\build-tools\33.0.2\aapt2.exe" (echo OK aapt2 33.0.2)
if exist "%SDK%\build-tools\34.0.0\d8.bat" (echo OK d8 34.0.0) else (if exist "%SDK%\build-tools\33.0.2\d8.bat" (echo OK d8 33.0.2))
if exist "%SDK%\build-tools\34.0.0\apksigner.bat" (echo OK apksigner) else (if exist "%SDK%\build-tools\33.0.2\apksigner.bat" (echo OK apksigner 33))
exit /b 0
