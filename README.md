# 🎙️ Zoom Caption Transcriber (Android & Huawei Tablet)

Aplikasi Android Native (Kotlin, tanpa ketergantungan GMS) untuk mencatat transkrip **Closed Caption / Live Transcript** rapat Zoom secara real-time di **HP Android** maupun **Tablet Huawei (HarmonyOS/EMUI)**—tetap berjalan normal meski memakai **TWS / earphone Bluetooth**.

## Struktur Proyek
* [`zoom-caption-transcriber-huawei-tablet-v5.0/`](zoom-caption-transcriber-huawei-tablet-v5.0/) — Proyek Android Gradle utama (aplikasi native v5.1, unit test, dan panduan lengkap di [`README_HUAWEI_TABLET.md`](zoom-caption-transcriber-huawei-tablet-v5.0/README_HUAWEI_TABLET.md)).
* [`.github/workflows/build.yml`](.github/workflows/build.yml) — Pipeline CI GitHub Actions untuk menjalankan unit test (`testDebugUnitTest`) dan menghasilkan artifact APK (`ZoomCaptionTranscriber-Huawei-APK`).

## Ringkasan Peningkatan v5.1
* **Kompatibilitas Android 14+ (`targetSdk 34`)**: Foreground service `dataSync|mediaProjection`, pendaftaran `MediaProjection.Callback`, reuse proyeksi aktif, dan izin notifikasi Android 13+.
* **Performa & Anti-Memory Leak**: OCR dipindahkan ke `HandlerThread` latar belakang, frame-diffing untuk hemat baterai, recycling bitmap, serta SQLite terindeks & asinkron (Coroutines `Dispatchers.IO`).
* **Accessibility Split-Screen & Parser Akurat**: Debouncing 180 ms, pembacaan lintas `windows` (mendukung Split-Screen & Android Live Caption), serta dukungan karakter Unicode penuh.
* **UI Responsif HP & Tablet**: `RecyclerView` + `DiffUtil` dengan smart auto-scroll, tab otomatis di layar HP Portrait dan Dual-Pane di Tablet Landscape, tombol **Bagikan**, serta tombol **✕ Batal** di overlay bidik.
* **HTTP Bridge UTF-8 Aman**: Pembacaan `Content-Length` berbasis byte, batas ukuran payload, dan endpoint `/health`.
