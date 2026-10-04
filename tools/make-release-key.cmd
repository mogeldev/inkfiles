@echo off
rem ---------------------------------------------------------------------------
rem  Creates the keystore a release build should be signed with.
rem
rem  Without this, `build-app.cmd release` falls back to the Android debug key - the one that
rem  ships with the SDK and that everyone has, so anyone could sign an update for this package
rem  name. The password is generated here and written next to the keystore.
rem
rem  KEEP keystore\ SOMEWHERE SAFE. Losing it means this app can never be updated again: Android
rem  only accepts an update signed with the same key. It is excluded by .gitignore on purpose.
rem
rem  usage: tools\make-release-key.cmd [CN]
rem ---------------------------------------------------------------------------
setlocal enabledelayedexpansion
set "PC=%~dp0.."
set "JDK=%PC%\tools\jdk17"
set "KEYTOOL=%JDK%\bin\keytool.exe"

if not exist "%KEYTOOL%" (
  echo [error] keytool not found at "%KEYTOOL%". Run bootstrap\fetch-jdk.cmd first.
  exit /b 1
)

set "NAME=%~1"
if "%NAME%"=="" set "NAME=Inkfiles"

set "DIR=%PC%\keystore"
set "STORE=%DIR%\release.keystore"
set "PROPS=%DIR%\release.properties"

if exist "%STORE%" (
  echo [error] "%STORE%" already exists.
  echo         Deleting and recreating it would make every installed copy un-updatable.
  echo         Delete it by hand if that is really what you want.
  exit /b 1
)

mkdir "%DIR%" 2>nul

rem A password with no characters that cmd, java or a properties file would need to escape.
for /f "delims=" %%p in ('node -e "process.stdout.write(require('crypto').randomBytes(24).toString('base64').replace(/[^A-Za-z0-9]/g,'').slice(0,24))"') do set "PASS=%%p"
if "%PASS%"=="" (
  echo [error] could not generate a password; is node on PATH?
  exit /b 1
)

"%KEYTOOL%" -genkeypair -v -keystore "%STORE%" ^
  -storepass "%PASS%" -keypass "%PASS%" ^
  -alias release -keyalg RSA -keysize 4096 -validity 10000 ^
  -dname "CN=%NAME%, O=%NAME%, C=US" || exit /b 1

> "%PROPS%" echo storeFile=release.keystore
>> "%PROPS%" echo storePassword=%PASS%
>> "%PROPS%" echo keyAlias=release
>> "%PROPS%" echo keyPassword=%PASS%

echo.
echo == release key created ==
echo    keystore : %STORE%
echo    secrets  : %PROPS%
echo    alias    : release
echo    password : %PASS%
echo.
echo    Back both files up now. Without them you cannot update an installed copy.
echo    build-app.cmd release picks them up automatically from here on.
