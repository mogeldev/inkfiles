@echo off
rem ---------------------------------------------------------------------------
rem  Compiles the vendored jcifs-ng fork into the jar the app links against.
rem
rem  third_party\jcifs-ng\src is jcifs-ng 2.1.10 with the Java SE parts Android does not
rem  have removed and four call sites moved onto the BouncyCastle this app already ships.
rem  third_party\README.md lists every change. It is compiled here rather than checked in as
rem  a jar so that the modification stays readable and reviewable.
rem
rem  Because the reduction happens in source, a class that still referred to a removed one
rem  would not compile - the "dangling reference" failure that tools\check-bc-strip.mjs
rem  guards against for the stripped BouncyCastle cannot arise here.
rem
rem  Writes tools\jcifs\jcifs-ng-android.jar. Delete that file to force a rebuild.
rem ---------------------------------------------------------------------------
setlocal enabledelayedexpansion
set "ROOT=%~dp0.."
set "SRC=%ROOT%\third_party\jcifs-ng\src"
set "OUTDIR=%ROOT%\tools\jcifs"
set "OUT=%OUTDIR%\jcifs-ng-android.jar"
set "WORK=%ROOT%\build\jcifs"
set "JDK=%ROOT%\tools\jdk17"
set "SDK=%ROOT%\tools\android-sdk"
set "JAVAC=%JDK%\bin\javac.exe"
set "JAR=%JDK%\bin\jar.exe"

set "BC=%ROOT%\tools\bc\bcprov-tls-1.60.jar"
if not exist "%BC%" call "%ROOT%\tools\strip-bc.cmd"

set "SLF=%ROOT%\third_party\slf4j\slf4j-api-1.7.36.jar"
set "ANDROID_JAR=%SDK%\platforms\android-23\android.jar"
if not exist "%ANDROID_JAR%" set "ANDROID_JAR=%SDK%\platforms\android-19\android.jar"

if not exist "%SRC%" (
  echo [error] missing "%SRC%"
  exit /b 1
)
if not exist "%JAVAC%" (
  echo [error] JDK not found, run bootstrap\fetch-jdk.cmd
  exit /b 1
)
if not exist "%ANDROID_JAR%" (
  echo [error] Android SDK platform not found under "%SDK%\platforms"
  exit /b 1
)
if not exist "%BC%" (
  echo [error] BouncyCastle not found at "%BC%"
  exit /b 1
)

if exist "%WORK%" rmdir /s /q "%WORK%"
mkdir "%WORK%" 2>nul
mkdir "%OUTDIR%" 2>nul

rem javac has no wildcard for "everything below here", so the file list goes in an argfile.
rem An argfile is safe here (unlike for d8): javac understands the quoted paths. javac also
rem treats a backslash as an escape character inside an argfile, so the paths are written with
rem forward slashes, which it accepts on Windows just as well.
> "%WORK%\sources.txt" (
  for /r "%SRC%" %%f in (*.java) do (
    set "ONE=%%f"
    set "ONE=!ONE:\=/!"
    echo "!ONE!"
  )
)

"%JAVAC%" -encoding UTF-8 --release 8 -nowarn -d "%WORK%\classes" ^
  -classpath "%ANDROID_JAR%;%SLF%;%BC%" ^
  @"%WORK%\sources.txt" || exit /b 1

"%JAR%" cfM "%OUT%" -C "%WORK%\classes" . || exit /b 1

rem A jar that lost the SMB client would still build an APK, so the entry points are checked.
node "%ROOT%\tools\check-jcifs.mjs" "%OUT%" || (
  echo [error] the built jar is missing classes the app needs
  del "%OUT%" 2>nul
  exit /b 1
)
echo        jcifs-ng for Android written to "%OUT%"
exit /b 0
