@echo off
title Kompilasi Otomatis APK Android & Tablet Huawei - Zoom Caption Transcriber v5.1
color 0A
echo ===============================================================================
echo   KOMPILASI APK NATIVE ANDROID / HARMONYOS v5.1
echo ===============================================================================
echo.

where gradle >nul 2>nul
if %ERRORLEVEL% EQU 0 (
    echo [INFO] Menjalankan unit test dan mengompilasi APK dengan Gradle sistem...
    call gradle testDebugUnitTest assembleRelease --no-daemon
    if errorlevel 1 (
        echo [GAGAL] Unit test atau kompilasi APK gagal. Periksa pesan error di atas.
        pause
        exit /b 1
    )
) else (
    echo [PERHATIAN] Gradle atau Android SDK belum terdeteksi di PC ini.
    echo.
    echo Cara Paling Cepat Mendapatkan File .APK Tanpa Instal Android Studio:
    echo 1. Unggah proyek ini ke akun GitHub Anda.
    echo 2. Buka tab "Actions" di GitHub - workflow .github/workflows/build.yml
    echo    akan otomatis menjalankan test dan mengompilasi file .APK!
    echo 3. Unduh artifact "ZoomCaptionTranscriber-Huawei-APK" dan instal di perangkat Android / Huawei Anda.
    pause
    exit /b 1
)

echo.
if exist "app\build\outputs\apk\release\app-release.apk" (
    copy /Y "app\build\outputs\apk\release\app-release.apk" "ZoomCaptionTranscriber-Android-v5.1.apk" >nul
    echo [SUKSES] File APK berhasil dibuat: ZoomCaptionTranscriber-Android-v5.1.apk
    echo Silakan kirim file tersebut ke HP Android / Tablet Huawei Anda untuk diinstal!
) else (
    echo [INFO] Periksa folder app\build\outputs\apk\ untuk hasil kompilasi.
)
pause
