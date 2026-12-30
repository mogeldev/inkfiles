@echo off
rem Fetch a JDK that the Android build tools can actually run under.
rem (JDK 25 removed -Djava.ext.dirs, which build-tools 33 d8.bat still passes.)
setlocal
set "PC=%~dp0.."
set "DL=%PC%\tools\downloads"
if not exist "%DL%" mkdir "%DL%"
set "JDKDIR=%PC%\tools\jdk17"
if exist "%JDKDIR%\bin\java.exe" (echo JDK already present & exit /b 0)

set "ZIP=%DL%\temurin17.zip"
if not exist "%ZIP%" (
  rem Resolved through Adoptium's assets API so the archive can be checked against its SHA-256.
  node "%~dp0fetch-jdk.mjs" "%ZIP%" || exit /b 1
)
if not exist "%JDKDIR%" mkdir "%JDKDIR%"
rem Windows tar silently drops entries of the Adoptium archive, so use PowerShell here.
powershell -NoProfile -Command "Expand-Archive -LiteralPath '%ZIP%' -DestinationPath '%JDKDIR%' -Force" || exit /b 1
for /d %%d in ("%JDKDIR%\jdk-17*") do (
  rem A plain "for" lists files only and would leave bin\ and lib\ behind.
  for /f "delims=" %%f in ('dir /b /a "%%d"') do move "%%d\%%f" "%JDKDIR%\" >nul || exit /b 1
  rmdir "%%d"
)
if exist "%JDKDIR%\bin\java.exe" (echo OK jdk17) else (echo MISSING jdk17 & exit /b 1)
"%JDKDIR%\bin\java.exe" -version
exit /b 0
