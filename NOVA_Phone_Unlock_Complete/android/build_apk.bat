@echo off
setlocal
title Build NOVA Unlock APK
cd /d "%~dp0"
echo Building Android APK (requires Android Studio / Android SDK + JDK 17)...
if exist "gradlew.bat" (
  call gradlew.bat assembleDebug
) else (
  gradle assembleDebug
)
if errorlevel 1 (
  echo.
  echo Local build failed. Either open this "android" folder in Android Studio
  echo (Build -> Build Bundle(s) / APK(s) -> Build APK(s))
  echo OR push the repository to GitHub to build the APK automatically via GitHub Actions!
  pause
  exit /b 1
)
echo.
echo SUCCESS! Your APK is at:
echo app\build\outputs\apk\debug\app-debug.apk
pause
