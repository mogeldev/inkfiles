@echo off
rem ---------------------------------------------------------------------------
rem  Runs tools\EpdProbe.java inside the device's own boot classpath.
rem
rem  The ROM's e-ink classes (ntx.fb.*, ntx.epd.*) are not part of android.jar, so
rem  javac cannot see them and the build machine cannot inspect them. app_process
rem  starts a plain JVM on the device with the framework classpath, which can.
rem
rem  usage: tools\run-epd-probe.cmd
rem ---------------------------------------------------------------------------
setlocal
set "PC=%~dp0.."
set "SDK=%PC%\tools\android-sdk"
set "JDK=%PC%\tools\jdk17"
set "BT=%SDK%\build-tools\33.0.2"
if not exist "%BT%\d8.bat" set "BT=%SDK%\build-tools\34.0.0"
set "ADB=%SDK%\platform-tools\adb.exe"
set "ANDROID_JAR=%SDK%\platforms\android-23\android.jar"
if not exist "%ANDROID_JAR%" set "ANDROID_JAR=%SDK%\platforms\android-19\android.jar"
set "OUT=%PC%\build\epdprobe"

if not exist "%ADB%" (
  echo [error] adb not found at "%ADB%".
  exit /b 1
)

mkdir "%OUT%" 2>nul
"%JDK%\bin\javac.exe" --release 8 -classpath "%ANDROID_JAR%" -d "%OUT%" "%~dp0EpdProbe.java" || exit /b 1
"%JDK%\bin\java.exe" -cp "%BT%\lib\d8.jar" com.android.tools.r8.D8 ^
  --min-api 19 --lib "%ANDROID_JAR%" --output "%OUT%" "%OUT%\EpdProbe.class" || exit /b 1

"%ADB%" push "%OUT%\classes.dex" /data/local/tmp/epdprobe.dex || exit /b 1
"%ADB%" shell "CLASSPATH=/data/local/tmp/epdprobe.dex app_process /system/bin EpdProbe"
