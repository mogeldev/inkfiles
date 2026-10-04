@echo off
rem Reduces BouncyCastle to the parts the lightweight TLS client needs.
rem
rem The published jar also carries the JCE provider, its JCA bridge, post-quantum code, X.509
rem store helpers and signed-jar metadata: roughly half its classes, none of which this app
rem ever loads. Dropping them keeps the dex small, which matters on Dalvik - every class the
rem ROM has to verify and link costs memory that is in short supply there.
rem
rem Writes tools\bc\bcprov-tls-1.60.jar. Delete that file to force a rebuild.
setlocal
set "ROOT=%~dp0.."
set "SRC=%ROOT%\tools\bc\bcprov-jdk15on-1.60.jar"
set "OUT=%ROOT%\tools\bc\bcprov-tls-1.60.jar"
set "WORK=%ROOT%\build\bcstrip"
set "JAR=%ROOT%\tools\jdk17\bin\jar.exe"

if not exist "%SRC%" (
  echo [error] missing "%SRC%"
  exit /b 1
)
if not exist "%JAR%" (
  echo [error] JDK not found, run bootstrap\fetch-jdk.cmd
  exit /b 1
)
if exist "%WORK%" rmdir /s /q "%WORK%"
mkdir "%WORK%" 2>nul
pushd "%WORK%"

"%JAR%" xf "%SRC%"
if errorlevel 1 (
  popd
  exit /b 1
)
for %%p in (jce jcajce x509 pqc) do if exist "org\bouncycastle\%%p" rmdir /s /q "org\bouncycastle\%%p"
if exist "META-INF" rmdir /s /q "META-INF"

"%JAR%" cfM "%OUT%" .
if errorlevel 1 (
  popd
  exit /b 1
)
popd

rem A surviving class that mentions a removed one would fail verification on Dalvik when it is
rem loaded - even if that code never runs - so this is checked rather than assumed.
node "%ROOT%\tools\check-bc-strip.mjs" "%OUT%" org/bouncycastle/jce/ org/bouncycastle/jcajce/ org/bouncycastle/x509/ org/bouncycastle/pqc/
if errorlevel 1 (
  echo [error] stripping left dangling references; keep the package in tools\strip-bc.cmd
  del "%OUT%" 2>nul
  exit /b 1
)
echo        stripped BouncyCastle written to "%OUT%"
exit /b 0
