@echo off
setlocal
cd /d "%~dp0.."

rem Structural check, link/class check, then the private-data gate over the site.
node tools\site-lint.mjs site || exit /b 1
node tools\site-check.mjs site || exit /b 1
node tools\check-release.mjs || exit /b 1

echo.
echo site checks passed
endlocal
