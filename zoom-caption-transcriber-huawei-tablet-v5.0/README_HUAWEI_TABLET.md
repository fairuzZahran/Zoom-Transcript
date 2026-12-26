# 🎙️ Zoom Caption Transcriber v5.1 — Android & Huawei Tablet Edition

Aplikasi **Native Android / HarmonyOS (`.apk`)** untuk menangkap, menyimpan, dan mengekspor transkrip **Closed Caption / Live Transcript** dari aplikasi **Zoom Android** (`us.zoom.videomeetings`) serta **Android Live Caption** secara real-time—**100% tetap berjalan saat memakai TWS / earphone Bluetooth** tanpa butuh root maupun Google Mobile Services (GMS).

---

## ✨ Fitur Utama v5.1

1. **🎧 100% Kompatibel dengan TWS / Earphone Bluetooth**
   - Bekerja dengan menyadap teks **Live Captions (CC)** langsung dari UI atau layar (bukan merekam speaker lewat mikrofon), sehingga transkripsi tetap berjalan lancar meski Anda mengikuti rapat menggunakan TWS.
2. **⚡ 3-Engine Hybrid Penangkap Caption Real-Time**
   - **Engine 1 — Direct UI Reader (`ZoomCaptionAccessibilityService.kt`)**: Membaca langsung teks dari UI Zoom Android maupun Android Live Caption (`com.google.android.as`) dengan debouncing 180 ms dan dukungan penuh **Split-Screen / Multi-Window**. **0% beban OCR, super hemat baterai, 100% presisi**.
   - **Engine 2 — Background OCR + Frame-Diffing (`ScreenCaptureOcrService.kt` & `CaptionImagePreprocessor.kt`)**: Berjalan di background `HandlerThread` dengan kompatibilitas penuh **Android 14+** (`MediaProjection.Callback`, `dataSync|mediaProjection`), deteksi perubahan frame untuk menghemat CPU/baterai, recycling bitmap otomatis, dan dukungan teks caption terang berwarna.
   - **Engine 3 — Local Browser Bridge (`127.0.0.1:18765/sync` & `/health`)**: Server HTTP lokal berbasis byte UTF-8 (aman untuk emoji & karakter non-ASCII) untuk sinkronisasi opsional dari Zoom Web.
3. **📱 Responsif untuk HP Android (Portrait) & Tablet (Landscape Dual-Pane)**
   - **HP Android / Layar Sempit**: Navigasi tab bersih antara **🎙️ Live & Transkrip** dan **🗂️ Riwayat Sesi**, tombol aksi scrollable, serta `RecyclerView` + `DiffUtil` dengan **smart auto-scroll**.
   - **Tablet Huawei MatePad / Landscape**: Tampilan studio **Dual-Pane** lengkap dengan pratinjau OCR live, status real-time per engine, pencarian lintas sesi, filter pembicara, ubah nama pembicara massal, **Bagikan (Share)** 1 ketuk, serta ekspor **Markdown (`.MD`)** & **Teks (`.TXT`)**.
4. **🎯 Pembidik 1x Sentuh & Jendela Mini Mengambang**
   - [`FloatingTargetPickerOverlay.kt`](app/src/main/java/id/zoomtranscriber/huawei/FloatingTargetPickerOverlay.kt) dilengkapi area seleksi jernih (cutout) dan tombol **✕ Batal**.
   - [`FloatingMiniWindow.kt`](app/src/main/java/id/zoomtranscriber/huawei/FloatingMiniWindow.kt) menggunakan ukuran responsif `dp` dengan pembatas tepi layar (*screen clamp*).

---

## 🚀 Cara Kompilasi `.APK`

### Cara A: Kompilasi Otomatis via GitHub Actions (Tanpa Instal Android Studio)
1. Buka tab **Actions** pada repositori GitHub ini, lalu pilih workflow **Build Huawei Tablet APK** (`.github/workflows/build.yml`).
2. Workflow akan otomatis menjalankan **Unit Tests** (`testDebugUnitTest`) lalu mengompilasi APK Debug & Release.
3. Unduh artifact **`ZoomCaptionTranscriber-Huawei-APK`**, ekstrak, lalu instal file `.apk`-nya di HP Android atau Tablet Huawei Anda.

### Cara B: Kompilasi Lokal di PC
1. Pastikan JDK 17+ dan Android SDK (API 34) tersedia.
2. Di Windows, jalankan **`KOMPILASI_APK_WINDOWS.bat`**, atau jalankan lewat terminal:
   ```bash
   gradle testDebugUnitTest assembleDebug assembleRelease --no-daemon
   ```
3. File APK tersedia di `app/build/outputs/apk/release/` dan `app/build/outputs/apk/debug/`.

---

## 📱 Panduan Penggunaan Singkat (HP Android & Tablet Huawei)

1. **Aktifkan Closed Captions (CC)** di rapat Zoom Anda (atau aktifkan **Live Caption** bawaan Android jika host tidak mengaktifkan CC).
2. **Mode Paling Hemat Baterai (Direkomendasikan)**: Ketuk **⚙️ Aksesibilitas (Tanpa OCR)** lalu aktifkan **Zoom Caption Transcriber** di pengaturan Aksesibilitas perangkat.
3. **Mode Bidik Visual OCR (Opsional)**: Centang **📌 Jendela Mengambang**, ketuk **🎯 Bidik 1x Sentuh**, lalu sentuh 1x pada teks caption Zoom (atau ketuk **✕ Batal** untuk membatalkan).
4. **Simpan / Bagikan**: Setelah rapat selesai, ketuk **📤 Bagikan**, **📝 Simpan .MD**, atau **📄 Simpan .TXT**.
