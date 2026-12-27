# Zoom Caption Transcriber v5.1 — Android & Huawei Tablet Edition

Aplikasi **Native Android / HarmonyOS (`.apk`)** dengan desain **iOS 26 Crystal Liquid Glass (Mode Terang & Gelap)** untuk menangkap, menyimpan, dan mengekspor transkrip **Closed Caption / Live Transcript** dari **Zoom Android** (`us.zoom.videomeetings`) serta **Android Live Caption** secara real-time — **100% kompatibel dengan TWS / earphone Bluetooth** dan berjalan **offline tanpa layanan Google Mobile Services (GMS)**.

---

## Fitur Utama v5.1

1. **100% Kompatibel dengan TWS / Earphone Bluetooth**
   - Menangkap teks **Live Captions (CC)** langsung dari UI atau layar (bukan merekam speaker lewat mikrofon), sehingga transkripsi tetap berjalan lancar saat Anda mengikuti rapat dengan TWS.
2. **Antarmuka iOS 26 Crystal Liquid Glass (Light + Dark)**
   - **HP Android Portrait**: Kanvas editorial lapang bebas kartu bertumpuk (hanya baris live terbaru yang disorot dengan aksen Emerald), tombol lensa kaca bulat di atas (**Riwayat**, **Tema Terang/Gelap**, **Jendela Mengambang PiP**), **Dynamic Pill** interaktif, serta **Floating Bottom Glass Pill Dock** (`Cari`, `Salin`, `Bagikan`, `Ekspor`) + tombol bulat **Play/Pause**.
   - **Tablet Huawei MatePad / Landscape (≥ 760dp)**: Panel **Riwayat** kaca melayang terpisah di sisi kiri + kanvas transkrip editorial luas di kanan + *Dynamic Island* di atas.
   - Otomatis memakai native dialog blur di Android 12+ dan *Optical Frost* 60/120fps di Android 8–11 / Huawei HarmonyOS / Battery Saver.
3. **3-Engine Hybrid Penangkap Caption Real-Time**
   - **Engine 1 — Auto-Caption Reader (`ZoomCaptionAccessibilityService.kt` + `AccessibilityCaptionFilter.kt`)**: Membaca otomatis subtitle Zoom Android & Android Live Caption (`com.google.android.as`) di background `HandlerThread` (debouncing 180 ms, mendukung **Split-Screen / Multi-Window**). **0% beban OCR, super hemat baterai**.
   - **Engine 2 — Cadangan OCR Layar On-Demand (`ScreenCaptureOcrService.kt` + `CaptionImageMath.kt`)**: Tersedia di dalam *Capture Control Sheet* (**Dynamic Pill → Cadangan OCR — Bidik 1x Sentuh** atau **Auto-Snap Caption Bawah**) untuk subtitle video/gambar. Dilengkapi *frame-diffing* grid 4×4 rapat, pemrosesan kontras adaptif, batas upscale anti-OOM (`2048×1024`), dan tombol **Hentikan** di notifikasi.
   - **Engine 3 — Opt-In Local Browser Bridge (`LocalBridgeHttpServer.kt` + `HttpBridgeProtocol.kt`)**: Nonaktif secara default; dapat dinyalakan dari **Dynamic Pill** untuk sinkronisasi Zoom Web di `127.0.0.1:18765/sync` dengan validasi `Host`, `Origin` (`*.zoom.us` / ekstensi), `Content-Type: application/json`, Bearer token terotasi per sesi, dan proteksi Slowloris.
4. **Deteksi Pembicara & Pemotongan Percakapan Cerdas (`CaptionParser.kt` & `TranscriptTurnEngine.kt`)**
   - Mengenali nama & gelar Indonesia/Zoom (`Dr.`, `Prof.`, `S.Kom.`, `(Host)`, `(You)`) tanpa salah memotong jam (`10:30`), URL (`https://`), penanda wacana (`Catatan:`), maupun akronim 2 huruf (`AI`, `PT`, `WA`, `UI`).
   - **Anti-spam caption diam**, **sliding-window stitching** (kata awal monolog panjang tidak hilang saat kotak caption Zoom ter-scroll), jendela potong adaptif (**8 detik** setelah tanda akhir kalimat `. ? !` / **25 detik** kalimat mengalir), dan prioritas lintas-engine (`Zoom Web Sync > Auto Caption > Live OCR`).
5. **Jendela Mini Mengambang & Pembidik Crystal HUD**
   - [`FloatingMiniWindow.kt`](app/src/main/java/id/zoomtranscriber/huawei/FloatingMiniWindow.kt): Mode ganda **Kartu Ekspansi ↔ Kapsul Ringkas**, tombol **Bidik**, **Play/Pause**, **Perkecil**, **Tutup**, animasi *edge-snap*, dan bebas digeser melintasi seluruh layar (termasuk Split-Screen MatePad) tanpa memburamkan layar Zoom di belakangnya.
   - [`FloatingTargetPickerOverlay.kt`](app/src/main/java/id/zoomtranscriber/huawei/FloatingTargetPickerOverlay.kt): Area seleksi jernih dengan 4 siku sudut neon emerald, grid bantu saat drag, banner kaca sadar poni/cutout, dan tombol kapsul merah **`Batal`**.
6. **Keamanan & Privasi Rapat**
   - `android:allowBackup="false"` + `data_extraction_rules.xml` (database transkrip tidak ikut terunggah ke cloud/ADB backup).
   - Scoping `AccessibilityService` khusus Zoom & Android Live Caption (tidak membaca browser, chat lain, maupun kolom `isPassword`/`isEditable`).
   - Opsi **Mode Privasi Layar (`FLAG_SECURE`)** di menu **Ekspor** (melindungi layar utama, dialog, dan mini-window dari screenshot/Recents), salin per-baris via **tekan lama (long-press)** dengan penanda clipboard sensitif, dan sanitasi ekspor **Markdown (`.MD`)**.

---

## Cara Kompilasi `.APK`

### Cara A: Kompilasi Otomatis via GitHub Actions (Tanpa Android Studio)
1. Buka tab **Actions** pada repositori GitHub ini, lalu pilih workflow **Build Android & Huawei Tablet APK** (`.github/workflows/build.yml`).
2. Workflow menjalankan seluruh **Unit/Stress/Security Tests** (`testDebugUnitTest`), **Android Lint** (`lintDebug`), lalu membangun APK Release ARM + R8.
3. Unduh artifact **`ZoomCaptionTranscriber-Release-APK`**, ekstrak, lalu instal file `.apk` di HP Android atau Tablet Huawei Anda.

### Cara B: Kompilasi Lokal di PC
1. Pastikan JDK 17+ dan Android SDK (API 34) tersedia.
2. Di Windows, jalankan **`KOMPILASI_APK_WINDOWS.bat`**, atau lewat terminal:
   ```bash
   gradle testDebugUnitTest lintDebug assembleRelease --no-daemon
   ```
3. File APK tersedia di `app/build/outputs/apk/release/`. (Untuk signing produksi permanen, setel variabel lingkungan `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, dan `ANDROID_KEY_PASSWORD`.)

---

## Panduan Penggunaan & Pengaturan Perangkat

1. **Aktifkan Sumber Auto-Caption (Direkomendasikan & Hemat Baterai)**
   - Ketuk **Dynamic Pill** di bagian atas layar (atau tombol **`Atur Sumber Auto-Caption`**) → pilih **`Auto-Caption Zoom & Live Caption`**.
   - **Pengguna Android 13–17 / Infinix / Tecno XOS (APK Sideload)**: Jika sakelar Aksesibilitas terkunci *"Setelan terbatas"*, ketuk **`Buka Info Aplikasi (Setelan Terbatas)`** di dalam sheet Dynamic Pill → ketuk ikon **⋮** di pojok kanan atas → pilih **Izinkan setelan terbatas**, lalu kembali aktifkan Aksesibilitas.
   - **Pengguna Huawei HarmonyOS / XOS**: Disarankan menonaktifkan pembatasan baterai latar belakang (*Pengaturan → Baterai → Peluncuran Aplikasi → Kelola secara manual*) agar layanan Aksesibilitas tidak dihentikan sistem saat rapat panjang.
2. **Mulai Merekam Rapat Zoom**
   - Aktifkan **Live Captions (CC)** di aplikasi Zoom (atau **Live Caption** Android).
   - Ketuk tombol bulat **Play** di pojok kanan bawah aplikasi Transcriber untuk mulai merekam (berubah menjadi hijau **Pause** saat aktif).
3. **Jendela Mengambang & Cadangan OCR (Opsional)**
   - Ketuk tombol bulat **PiP (Jendela Mengambang)** di header atas untuk menampilkan caption live di atas Zoom.
   - Untuk subtitle video/gambar yang tidak terbaca Aksesibilitas, ketuk **Dynamic Pill → `Cadangan OCR — Bidik 1x Sentuh`** (atau ketuk ikon bidik pada Jendela Mengambang), lalu sentuh 1x pada teks subtitle atau ketuk **`Batal`**.
4. **Cari, Salin, Bagikan & Ekspor**
   - Gunakan *Floating Bottom Dock*: **`Cari`** (termasuk filter pembicara), **`Salin`**, **`Bagikan`**, atau **`Ekspor`** → **`Simpan Markdown (.MD)`**, **`Simpan Teks Polos (.TXT)`**, **`Ubah Nama Pembicara Massal`**, atau **`Mode Privasi Layar (FLAG_SECURE)`**.
   - Tekan lama (*long-press*) pada satu baris transkrip untuk menyalin baris tersebut saja.
