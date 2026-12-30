@echo off
rem ---------------------------------------------------------------------------
rem  Builds the Inkfiles APK without Gradle.
rem
rem  Pipeline: aapt2 compile -> aapt2 link -> javac -> d8 -> zip -> zipalign
rem            -> apksigner
rem
rem  Optional argument: "release" to build a minified, debug-symbol-free APK.
rem ---------------------------------------------------------------------------
setlocal enabledelayedexpansion
set "PC=%~dp0."
set "PC=%PC:~0,-1%"
set "APP=%PC%\app"
set "RES=%APP%\src\main\res"
set "SRC=%APP%\src\main\java"
set "MANIFEST=%APP%\src\main\AndroidManifest.xml"
set "ASSETS=%APP%\src\main\assets"
set "BUILD=%PC%\build"
set "GEN=%BUILD%\gen"
set "CLASSES=%BUILD%\classes"
set "DEX=%BUILD%\dex"
set "APKOUT=%PC%\dist"

set "SDK=%PC%\tools\android-sdk"
set "JDK=%PC%\tools\jdk17"
rem Compile against a newer platform than the minimum: the runtime permission API and
rem several bugfixes only exist from API 23 on. minSdk / targetSdk stay at 19 for KitKat.
set "COMPILE_PLATFORM=android-23"
if not exist "%SDK%\platforms\%COMPILE_PLATFORM%\android.jar" set "COMPILE_PLATFORM=android-19"
if not exist "%SDK%\platforms\android-19\android.jar" (
  echo [error] Android SDK not found at "%SDK%".
  echo         Run bootstrap\fetch-sdk-manual.cmd first.
  exit /b 1
)
if not exist "%JDK%\bin\javac.exe" (
  echo [error] JDK 17 not found at "%JDK%".
  echo         Run bootstrap\fetch-jdk.cmd first.
  exit /b 1
)

if /i "%~1"=="release" (set "MODE=release") else (set "MODE=debug")

set "BT=%SDK%\build-tools\33.0.2"
if not exist "%BT%\aapt2.exe" set "BT=%SDK%\build-tools\34.0.0"
if not exist "%BT%\aapt2.exe" (
  echo [error] No build-tools with aapt2 found under "%SDK%\build-tools".
  exit /b 1
)

set "ANDROID_JAR=%SDK%\platforms\%COMPILE_PLATFORM%\android.jar"
set "JAVAC=%JDK%\bin\javac.exe"
set "JAVA=%JDK%\bin\java.exe"
set "KEYTOOL=%JDK%\bin\keytool.exe"
set "D8JAR=%BT%\lib\d8.jar"
set "APKSIGNER=%BT%\lib\apksigner.jar"

rem BouncyCastle's lightweight TLS: the HTTPS implementation, because the platform's own TLS
rem library on the target ROM cannot offer a cipher suite a current server accepts. The
rem stripped jar holds only the classes that client can reach; tools\strip-bc.cmd rebuilds it.
set "BCJAR=%PC%\tools\bc\bcprov-tls-1.60.jar"
if not exist "%BCJAR%" call "%PC%\tools\strip-bc.cmd"
if not exist "%BCJAR%" (
  echo [error] BouncyCastle not found at "%BCJAR%"
  exit /b 1
)

rem The SMB client: a reduced, Android-targeted fork of jcifs-ng, compiled by
rem tools\build-jcifs.cmd from third_party\jcifs-ng\src. It shares the same BouncyCastle the
rem TLS client uses and logs through slf4j, so all three jars travel together through javac,
rem d8 and the APK check.
set "SMBJAR=%PC%\tools\jcifs\jcifs-ng-android.jar"
if not exist "%SMBJAR%" call "%PC%\tools\build-jcifs.cmd"
if not exist "%SMBJAR%" (
  echo [error] jcifs-ng not found at "%SMBJAR%"
  exit /b 1
)
set "SLF4JAPI=%PC%\third_party\slf4j\slf4j-api-1.7.36.jar"
set "SLF4JNOP=%PC%\third_party\slf4j\slf4j-nop-1.7.36.jar"
if not exist "%SLF4JAPI%" (
  echo [error] slf4j-api not found at "%SLF4JAPI%"
  exit /b 1
)
if not exist "%SLF4JNOP%" (
  echo [error] slf4j-nop not found at "%SLF4JNOP%"
  exit /b 1
)
set "SMBLIBS=%SMBJAR%;%SLF4JAPI%;%SLF4JNOP%"

echo == Inkfiles build (%MODE%) ==
echo    sdk      : %SDK%
echo    tools    : %BT%
echo    jdk      : %JDK%

rem ---------------------------------------------------------------- clean
if exist "%BUILD%" rmdir /s /q "%BUILD%"
mkdir "%GEN%" 2>nul
mkdir "%CLASSES%" 2>nul
mkdir "%DEX%" 2>nul
if not exist "%APKOUT%" mkdir "%APKOUT%"

rem ------------------------------------------------------------- icons
echo [1/10] generating icons ...
node "%PC%\tools\make-icons.mjs" "%RES%" || exit /b 1

rem ------------------------------------------------- resources (aapt2)
echo [2/10] compiling resources ...
"%BT%\aapt2.exe" compile --dir "%RES%" -o "%BUILD%\res.zip" || exit /b 1

echo [3/10] linking resources ...
set "ASSETFLAG="
if exist "%ASSETS%" set "ASSETFLAG=-A "%ASSETS%""
"%BT%\aapt2.exe" link ^
  -o "%BUILD%\base.apk" ^
  -I "%ANDROID_JAR%" ^
  --manifest "%MANIFEST%" ^
  --java "%GEN%" ^
  --min-sdk-version 19 ^
  --target-sdk-version 19 ^
  --version-code 3 --version-name 1.1.1 ^
  %ASSETFLAG% ^
  "%BUILD%\res.zip" || exit /b 1

rem ------------------------------------------------------------------ java
echo [4/10] compiling java ...
rem javac walks -sourcepath for everything the entry points reference, which avoids
rem quoting pitfalls with an @argfile full of Windows paths. The classes that only a layout
rem names - a custom view is looked up by reflection, so nothing in Java refers to it - have to
rem be listed by hand: CrumbBar, TransferPanel and StorageGaugeView are named by XML.
rem --release 8 keeps the Java 8 language level without handing javac a bootclasspath it
rem would then miss java.lang.invoke from (which breaks desugaring of method references).
"%JAVAC%" -encoding UTF-8 --release 8 -classpath "%ANDROID_JAR%;%BCJAR%;%SMBLIBS%" ^
  -sourcepath "%SRC%;%GEN%" -d "%CLASSES%" -nowarn ^
  "%SRC%\com\dsh\inkfiles\MainActivity.java" ^
  "%SRC%\com\dsh\inkfiles\ConnectActivity.java" ^
  "%SRC%\com\dsh\inkfiles\ServersActivity.java" ^
  "%SRC%\com\dsh\inkfiles\ViewerActivity.java" ^
  "%SRC%\com\dsh\inkfiles\SettingsActivity.java" ^
  "%SRC%\com\dsh\inkfiles\FilesProvider.java" ^
  "%SRC%\com\dsh\inkfiles\InkfilesApp.java" ^
  "%SRC%\com\dsh\inkfiles\android\CrumbBar.java" ^
  "%SRC%\com\dsh\inkfiles\android\TransferPanel.java" ^
  "%SRC%\com\dsh\inkfiles\android\StorageGaugeView.java" ^
  "%SRC%\com\dsh\inkfiles\android\HttpUrlTransport.java" ^
  "%SRC%\com\dsh\inkfiles\dav\BcTlsTransport.java" ^
  "%SRC%\com\dsh\inkfiles\dav\BcTlsClient.java" || exit /b 1

rem ------------------------------------------------------------------- dex
echo [5/10] dexing ...
rem d8 reads @argfiles itself and does not understand quoted paths, so keep them bare.
> "%BUILD%\classes.txt" (for /r "%CLASSES%" %%f in (*.class) do @echo %%f)
set "D8FLAGS=--min-api 19"
if /i "%MODE%"=="release" set "D8FLAGS=%D8FLAGS% --release"
"%JAVA%" -cp "%D8JAR%" com.android.tools.r8.D8 %D8FLAGS% ^
  --lib "%ANDROID_JAR%" --output "%DEX%" ^
  @"%BUILD%\classes.txt" "%BCJAR%" "%SMBJAR%" "%SLF4JAPI%" "%SLF4JNOP%" || exit /b 1

rem -------------------------------------------------------------- package
echo [6/10] packaging ...
copy /y "%BUILD%\base.apk" "%BUILD%\unsigned.apk" >nul || exit /b 1
pushd "%DEX%"
"%JDK%\bin\jar.exe" uf "%BUILD%\unsigned.apk" classes.dex || (popd & exit /b 1)
popd
if exist "%DEX%\classes2.dex" (
  pushd "%DEX%"
  "%JDK%\bin\jar.exe" uf "%BUILD%\unsigned.apk" classes2.dex || (popd & exit /b 1)
  popd
)

rem ------------------------------------------------------------- align + sign
echo [7/10] aligning ...
"%BT%\zipalign.exe" -f 4 "%BUILD%\unsigned.apk" "%BUILD%\aligned.apk" || exit /b 1

set "KEYSTORE=%PC%\keystore\debug.keystore"
set "KSALIAS=androiddebugkey"
set "KSPASS=android"
set "KEYPASS=android"
set "KSLABEL=the public Android debug key"

rem The two variants never share a key. Debug is always the SDK's debug key; release is always
rem the key made by tools\make-release-key.cmd, and a release build stops rather than fall back
rem to the debug key - that key is published with the SDK, so anyone could sign an update for
rem this package name with it.
if /i "%MODE%"=="release" (
  if not exist "%PC%\keystore\release.properties" (
    echo [error] a release build needs its own key, and keystore\release.properties is missing.
    echo         Create it once with:   tools\make-release-key.cmd
    echo         For everyday work use: build-app.cmd        ^(debug key^)
    exit /b 1
  )
  for /f "usebackq tokens=1,2 delims==" %%a in ("%PC%\keystore\release.properties") do (
    if /i "%%a"=="storeFile" set "KSFILE=%%b"
    if /i "%%a"=="storePassword" set "KSPASS=%%b"
    if /i "%%a"=="keyAlias" set "KSALIAS=%%b"
    if /i "%%a"=="keyPassword" set "KEYPASS=%%b"
  )
  if not defined KSFILE (
    echo [error] keystore\release.properties has no storeFile line.
    exit /b 1
  )
  set "KEYSTORE=%PC%\keystore\!KSFILE!"
  set "KSLABEL=the release key keystore\!KSFILE!"
  if not exist "!KEYSTORE!" (
    echo [error] keystore\release.properties names !KSFILE!, which does not exist.
    exit /b 1
  )
)

if not exist "%KEYSTORE%" (
  echo       creating a debug keystore ...
  mkdir "%PC%\keystore" 2>nul
  "%KEYTOOL%" -genkeypair -v -keystore "%KEYSTORE%" -storepass android -keypass android ^
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 ^
    -dname "CN=Android Debug,O=Android,C=US" >nul || exit /b 1
)

echo [8/10] signing with %KSLABEL% ...
set "OUTAPK=%APKOUT%\inkfiles-%MODE%.apk"
"%JAVA%" -jar "%APKSIGNER%" sign ^
  --ks "%KEYSTORE%" --ks-pass "pass:%KSPASS%" --key-pass "pass:%KEYPASS%" ^
  --ks-key-alias "%KSALIAS%" ^
  --min-sdk-version 19 ^
  --out "%OUTAPK%" "%BUILD%\aligned.apk" || exit /b 1

echo [9/10] verifying ...
"%JAVA%" -jar "%APKSIGNER%" verify --min-sdk-version 19 --print-certs "%OUTAPK%" || exit /b 1
node "%PC%\tools\verify-apk.mjs" "%OUTAPK%" "%BCJAR%" "%SMBJAR%" "%SLF4JAPI%" "%SLF4JNOP%" || exit /b 1

rem Nothing private may ship. This checks the source tree and the finished APK for server
rem addresses, IP addresses, account names and glyph traps; the rules live in the script.
echo [10/10] release check ...
node "%PC%\tools\check-release.mjs" "%OUTAPK%" || exit /b 1

echo.
echo == done ==
for %%f in ("%OUTAPK%") do echo    %%~ff
"%BT%\aapt.exe" dump badging "%OUTAPK%" | findstr /b "package application-label launchable-activity sdkVersion targetSdkVersion"
set "BUILD_RESULT=0"
exit /b 0
