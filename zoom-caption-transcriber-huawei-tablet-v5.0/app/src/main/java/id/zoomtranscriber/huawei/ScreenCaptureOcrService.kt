package id.zoomtranscriber.huawei

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * ENGINE 2 & 3:
 * - Menangkap layar HP Android / Tablet Huawei secara berkala (350ms) pada background `HandlerThread`
 *   menggunakan `MediaProjection`.
 * - Kompatibel penuh dengan Android 14+ (API 34+): memakai tipe `dataSync` saat startup, mempromosikan ke
 *   `mediaProjection` hanya setelah izin diterima, mendaftarkan `MediaProjection.Callback`, serta memakai
 *   `virtualDisplay.resize()` + `setSurface()` (tanpa memanggil `createVirtualDisplay()` ulang).
 * - Bebas kebocoran & crash bitmap: salinan thumbnail terpisah, recycling aman, guard `ocrInFlight` anti-deadlock,
 *   callback ML Kit & penulisan SQLite di background executor, serta teardown sinkron di `ocrThread`.
 * - Menjalankan Local HTTP Server byte-accurate (UTF-8 aman, `reuseAddress = true`) di `127.0.0.1:18765`.
 */
class ScreenCaptureOcrService : Service() {

    companion object {
        const val ACTION_START_PROJECTION = "ACTION_START_PROJECTION"
        const val ACTION_OPEN_PICKER = "ACTION_OPEN_PICKER"
        const val ACTION_AUTO_SNAP_BOTTOM = "ACTION_AUTO_SNAP_BOTTOM"
        const val ACTION_SCAN_ONCE = "ACTION_SCAN_ONCE"
        const val ACTION_STOP = "ACTION_STOP"
        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_RESULT_DATA = "EXTRA_RESULT_DATA"
        const val EXTRA_POST_ACTION = "EXTRA_POST_ACTION"

        private const val NOTIF_CHANNEL_ID = "zoom_transcriber_huawei_channel"
        private const val NOTIF_ID = 5001
        private const val OCR_POLL_INTERVAL_MS = 350L
        private const val BRIDGE_PORT = 18765
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var ocrThread: HandlerThread
    private lateinit var ocrHandler: Handler
    private val ocrCallbackExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "OcrCallbackIngestThread").apply { isDaemon = true }
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensity = 0

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val ocrInFlight = AtomicBoolean(false)
    private val isDestroyed = AtomicBoolean(false)
    @Volatile
    private var isLoopRunning = false
    @Volatile
    private var isProjectionFgsActive = false
    private var lastCropFingerprint: Long? = null

    private var bridgeServerSocket: ServerSocket? = null
    private var bridgeExecutor: ExecutorService? = null
    private var overlayPicker: FloatingTargetPickerOverlay? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (isDestroyed.get()) return
            ocrHandler.post {
                releaseCapturePipeline()
                TranscriptRepository.setOcrProjectionActive(false)
                isProjectionFgsActive = false
                mainHandler.post {
                    if (!isDestroyed.get()) {
                        startForegroundCompat(withMediaProjection = false)
                    }
                }
            }
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (isDestroyed.get() || width <= 0 || height <= 0) return
            ocrHandler.post {
                if (!isDestroyed.get() && virtualDisplay != null && (width != captureWidth || height != captureHeight)) {
                    resizeVirtualDisplayInPlace(width, height, captureDensity.coerceAtLeast(160))
                }
            }
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isLoopRunning || isDestroyed.get()) return
            if (TranscriptRepository.isRecording) {
                performSingleOcrTick(forceScan = false)
            }
            if (isLoopRunning && !isDestroyed.get()) {
                ocrHandler.postDelayed(this, OCR_POLL_INTERVAL_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ocrThread = HandlerThread("OcrWorkerThread").apply { start() }
        ocrHandler = Handler(ocrThread.looper)
        startForegroundCompat(withMediaProjection = false)
        ocrHandler.post {
            TranscriptRepository.init(applicationContext)
        }
        startBrowserBridgeServer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val postAction = intent.getStringExtra(EXTRA_POST_ACTION)
                if (resultCode == Activity.RESULT_OK && data != null) {
                    // Android 14+: wajib startForeground dengan MEDIA_PROJECTION sebelum getMediaProjection()
                    isProjectionFgsActive = true
                    startForegroundCompat(withMediaProjection = true)
                    ocrHandler.post {
                        if (!isDestroyed.get()) {
                            setupMediaProjection(resultCode, data, postAction)
                        }
                    }
                } else {
                    startForegroundCompat(withMediaProjection = isProjectionFgsActive)
                }
            }
            ACTION_OPEN_PICKER -> {
                startForegroundCompat(withMediaProjection = isProjectionFgsActive)
                ocrHandler.post {
                    if (!isDestroyed.get()) waitForFrameThenOpenPicker(attemptsLeft = 10)
                }
            }
            ACTION_AUTO_SNAP_BOTTOM -> {
                startForegroundCompat(withMediaProjection = isProjectionFgsActive)
                ocrHandler.post {
                    if (!isDestroyed.get()) waitForFrameThenAutoSnap(attemptsLeft = 10)
                }
            }
            ACTION_SCAN_ONCE -> {
                startForegroundCompat(withMediaProjection = isProjectionFgsActive)
                ocrHandler.post {
                    if (!isDestroyed.get()) performSingleOcrTick(forceScan = true)
                }
            }
            ACTION_STOP -> {
                stopSelf()
            }
            else -> {
                // Pastikan startForeground selalu dipanggil ketika MainActivity memanggil startForegroundService() ulang
                startForegroundCompat(withMediaProjection = isProjectionFgsActive)
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Android 14+ mengirim onCapturedContentResize (mendukung single-app & full screen);
        // untuk API < 34, tangani perubahan orientasi layar lewat in-place resize.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !isDestroyed.get()) {
            ocrHandler.post {
                if (!isDestroyed.get() && virtualDisplay != null) {
                    val (sw, sh, density) = getCurrentScreenMetrics()
                    if (sw != captureWidth || sh != captureHeight) {
                        resizeVirtualDisplayInPlace(sw, sh, density)
                    }
                }
            }
        }
    }

    private fun startForegroundCompat(withMediaProjection: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                NOTIF_CHANNEL_ID,
                "Zoom Caption Real-Time Scanner",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(chan)
        }

        val contentText = if (withMediaProjection) {
            "OCR Layar & Local Bridge aktif (0.35s in-memory)"
        } else {
            "Local Browser Bridge (127.0.0.1:$BRIDGE_PORT) siap menerima transkrip"
        }

        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIF_CHANNEL_ID)
                .setContentTitle("Zoom Caption Transcriber v5.1 Aktif")
                .setContentText(contentText)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Zoom Caption Transcriber v5.1 Aktif")
                .setContentText(contentText)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .build()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fgsType = if (withMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            startForeground(NOTIF_ID, notif, fgsType)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun getCurrentScreenMetrics(): Triple<Int, Int, Int> {
        val dm = resources.displayMetrics
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val bounds = wm.currentWindowMetrics.bounds
            Triple(
                bounds.width().coerceAtLeast(1),
                bounds.height().coerceAtLeast(1),
                dm.densityDpi.coerceAtLeast(160)
            )
        } else {
            Triple(
                dm.widthPixels.coerceAtLeast(1),
                dm.heightPixels.coerceAtLeast(1),
                dm.densityDpi.coerceAtLeast(160)
            )
        }
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent, postAction: String?) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        releaseCapturePipeline()

        val projection = try {
            mpm.getMediaProjection(resultCode, data)
        } catch (_: Exception) {
            null
        }

        if (projection == null) {
            isProjectionFgsActive = false
            TranscriptRepository.setOcrProjectionActive(false)
            mainHandler.post {
                if (!isDestroyed.get()) {
                    startForegroundCompat(withMediaProjection = false)
                }
            }
            return
        }

        mediaProjection = projection
        // Wajib di Android 14+ (API 34+) sebelum memanggil createVirtualDisplay
        projection.registerCallback(projectionCallback, ocrHandler)

        val (sw, sh, density) = getCurrentScreenMetrics()
        createInitialVirtualDisplay(projection, sw, sh, density)
        lastCropFingerprint = null
        TranscriptRepository.setOcrProjectionActive(true)

        if (!isLoopRunning) {
            isLoopRunning = true
            ocrHandler.postDelayed(pollRunnable, OCR_POLL_INTERVAL_MS)
        }

        when (postAction) {
            ACTION_OPEN_PICKER -> waitForFrameThenOpenPicker(attemptsLeft = 12)
            ACTION_AUTO_SNAP_BOTTOM -> waitForFrameThenAutoSnap(attemptsLeft = 12)
        }
    }

    private fun createInitialVirtualDisplay(projection: MediaProjection, sw: Int, sh: Int, density: Int) {
        captureWidth = sw
        captureHeight = sh
        captureDensity = density

        val reader = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "ZoomCaptionCapture",
            sw,
            sh,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            ocrHandler
        )
    }

    /**
     * Mengubah dimensi capture tanpa membuat VirtualDisplay baru (Android 14+ hanya mengizinkan
     * satu kali createVirtualDisplay() per sesi MediaProjection).
     */
    private fun resizeVirtualDisplayInPlace(sw: Int, sh: Int, density: Int) {
        val vd = virtualDisplay ?: return
        captureWidth = sw
        captureHeight = sh
        captureDensity = density

        val oldReader = imageReader
        val newReader = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 2)
        imageReader = newReader
        try {
            vd.resize(sw, sh, density)
            vd.setSurface(newReader.surface)
        } catch (_: Exception) {
            newReader.close()
            imageReader = oldReader
            return
        }
        oldReader?.close()
        lastCropFingerprint = null
    }

    private fun releaseCapturePipeline() {
        isLoopRunning = false
        ocrHandler.removeCallbacks(pollRunnable)
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.let { proj ->
            try { proj.unregisterCallback(projectionCallback) } catch (_: Exception) {}
            try { proj.stop() } catch (_: Exception) {}
        }
        mediaProjection = null
    }

    private fun grabFullScreenBitmap(): Bitmap? {
        if (isDestroyed.get()) return null
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return null

        return try {
            val width = image.width
            val height = image.height
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * width

            val paddedBmp = Bitmap.createBitmap(
                width + rowPadding / pixelStride,
                height,
                Bitmap.Config.ARGB_8888
            )
            paddedBmp.copyPixelsFromBuffer(buffer)
            if (rowPadding == 0) {
                paddedBmp
            } else {
                val cropped = Bitmap.createBitmap(paddedBmp, 0, 0, width, height)
                paddedBmp.recycle()
                cropped
            }
        } catch (_: Exception) {
            null
        } finally {
            image.close()
        }
    }

    private fun performSingleOcrTick(forceScan: Boolean) {
        if (isDestroyed.get()) return
        if (!ocrInFlight.compareAndSet(false, true)) return

        var handedOffToMlKit = false
        var processedBmp: Bitmap? = null

        try {
            val fullBmp = grabFullScreenBitmap() ?: return

            var rawCrop: Bitmap? = null
            try {
                val r = TranscriptRepository.captureRect
                val x = r.x.coerceIn(0, max(0, fullBmp.width - 20))
                val y = r.y.coerceIn(0, max(0, fullBmp.height - 20))
                val w = min(r.w.coerceAtLeast(20), fullBmp.width - x)
                val h = min(r.h.coerceAtLeast(20), fullBmp.height - y)
                rawCrop = Bitmap.createBitmap(fullBmp, x, y, w, h)
            } finally {
                // Jika captureRect mencakup seluruh layar pada bitmap immutable, createBitmap dapat
                // mengembalikan instance fullBmp yang sama — jangan recycle jika masih dipakai rawCrop.
                if (rawCrop !== fullBmp) {
                    fullBmp.recycle()
                }
            }

            val crop = rawCrop ?: return
            val fingerprint = CaptionImagePreprocessor.computeFastFingerprint(crop)
            if (!forceScan && fingerprint == lastCropFingerprint) {
                crop.recycle()
                return
            }
            lastCropFingerprint = fingerprint

            processedBmp = try {
                CaptionImagePreprocessor.preprocessCaptionBitmapForOcr(crop)
            } finally {
                crop.recycle()
            }

            val bmpForOcr = processedBmp ?: return

            // Buat salinan thumbnail terpisah yang DIJAMIN bukan instance bmpForOcr
            val thumbW = min(340, bmpForOcr.width)
            val thumbH = max(24, (bmpForOcr.height.toFloat() * thumbW / bmpForOcr.width.coerceAtLeast(1)).toInt())
            val scaledThumb = Bitmap.createScaledBitmap(bmpForOcr, thumbW, thumbH, true)
            val distinctThumb = if (scaledThumb === bmpForOcr) {
                bmpForOcr.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                scaledThumb
            }
            if (distinctThumb != null) {
                TranscriptRepository.notifyProcessedBitmap(distinctThumb)
            }

            val inputImage = InputImage.fromBitmap(bmpForOcr, 0)
            handedOffToMlKit = true
            recognizer.process(inputImage)
                .addOnSuccessListener(ocrCallbackExecutor) { visionText ->
                    if (isDestroyed.get()) return@addOnSuccessListener
                    val ocrLines = mutableListOf<OcrLine>()
                    for (block in visionText.textBlocks) {
                        for (line in block.lines) {
                            val box = line.boundingBox
                            val txt = line.text.trim()
                            if (txt.length >= 2) {
                                ocrLines.add(
                                    OcrLine(
                                        y = box?.top ?: 0,
                                        h = (box?.height() ?: 24).coerceAtLeast(12),
                                        text = txt
                                    )
                                )
                            }
                        }
                    }
                    if (ocrLines.isNotEmpty()) {
                        val items = CaptionParser.parseOcrLinesToItems(ocrLines)
                        if (items.isNotEmpty()) {
                            TranscriptRepository.ingestCaptionItems(items, "Live OCR")
                        }
                    }
                }
                .addOnCompleteListener(ocrCallbackExecutor) {
                    if (!bmpForOcr.isRecycled) {
                        bmpForOcr.recycle()
                    }
                    ocrInFlight.set(false)
                }
        } catch (_: Exception) {
            // Tangkap pengecualian sinkron agar ocrInFlight tidak pernah macet permanen
        } finally {
            if (!handedOffToMlKit) {
                processedBmp?.let { if (!it.isRecycled) it.recycle() }
                ocrInFlight.set(false)
            }
        }
    }

    private fun waitForFrameThenOpenPicker(attemptsLeft: Int) {
        if (isDestroyed.get()) return
        val screenBmp = grabFullScreenBitmap()
        if (screenBmp == null && attemptsLeft > 0 && mediaProjection != null) {
            ocrHandler.postDelayed({ waitForFrameThenOpenPicker(attemptsLeft - 1) }, 80L)
            return
        }
        mainHandler.post {
            if (isDestroyed.get()) {
                screenBmp?.recycle()
                return@post
            }
            overlayPicker?.dismiss()
            overlayPicker = FloatingTargetPickerOverlay(
                context = this,
                screenSnapshot = screenBmp,
                onRectLocked = { lockedRect ->
                    TranscriptRepository.updateCaptureRect(lockedRect)
                    if (!isDestroyed.get()) {
                        ocrHandler.post {
                            lastCropFingerprint = null
                            performSingleOcrTick(forceScan = true)
                        }
                    }
                },
                onCancelled = {}
            )
            overlayPicker?.show()
        }
    }

    private fun waitForFrameThenAutoSnap(attemptsLeft: Int) {
        if (isDestroyed.get()) return
        val screenBmp = grabFullScreenBitmap()
        if (screenBmp == null) {
            if (attemptsLeft > 0 && mediaProjection != null) {
                ocrHandler.postDelayed({ waitForFrameThenAutoSnap(attemptsLeft - 1) }, 80L)
            }
            return
        }
        val snapped = try {
            CaptionImagePreprocessor.autoSnapCaptionBox(
                screenBmp,
                (screenBmp.width * 0.45).toInt(),
                (screenBmp.height * 0.86).toInt()
            )
        } finally {
            screenBmp.recycle()
        }
        TranscriptRepository.updateCaptureRect(snapped)
        lastCropFingerprint = null
        performSingleOcrTick(forceScan = true)
    }

    /**
     * Local HTTP Bridge (127.0.0.1:18765/sync & /health) dengan pembacaan byte UTF-8 akurat,
     * `reuseAddress = true`, timeout socket, dan thread pool terbatas.
     */
    private fun startBrowserBridgeServer() {
        val pool = Executors.newFixedThreadPool(4)
        bridgeExecutor = pool

        val acceptThread = Thread({
            try {
                val server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), BRIDGE_PORT), 16)
                }
                bridgeServerSocket = server
                TranscriptRepository.setBridgeRunning(true)
                while (!server.isClosed && !isDestroyed.get()) {
                    val client = server.accept()
                    pool.execute { handleBridgeClient(client) }
                }
            } catch (_: Exception) {
                // Normal saat socket ditutup di onDestroy()
            } finally {
                TranscriptRepository.setBridgeRunning(false)
            }
        }, "ZoomBrowserBridge").apply { isDaemon = true }
        acceptThread.start()
    }

    private fun handleBridgeClient(client: Socket) {
        try {
            client.soTimeout = 3000
            val req = HttpBridgeProtocol.readRequest(client.getInputStream())
            val responseBytes = when {
                req == null -> HttpBridgeProtocol.buildJsonResponse(400, "Bad Request", "{\"error\":\"empty_request\"}")
                req.method == "OPTIONS" -> HttpBridgeProtocol.buildJsonResponse(200, "OK", "{\"status\":\"ok\"}")
                req.method == "GET" && req.path == "/health" ->
                    HttpBridgeProtocol.buildJsonResponse(200, "OK", "{\"status\":\"ok\",\"version\":\"5.1\"}")
                req.method == "POST" && req.path == "/sync" -> {
                    val parsedList = HttpBridgeProtocol.parseSyncItems(req.body)
                    if (parsedList.isNotEmpty()) {
                        TranscriptRepository.ingestCaptionItems(parsedList, "Zoom Web Sync")
                    }
                    HttpBridgeProtocol.buildJsonResponse(
                        200,
                        "OK",
                        "{\"status\":\"ok\",\"ingested\":${parsedList.size}}"
                    )
                }
                else -> HttpBridgeProtocol.buildJsonResponse(404, "Not Found", "{\"error\":\"not_found\"}")
            }
            client.getOutputStream().write(responseBytes)
            client.getOutputStream().flush()
        } catch (_: IllegalArgumentException) {
            try {
                val err = HttpBridgeProtocol.buildJsonResponse(413, "Payload Too Large", "{\"error\":\"invalid_or_large_payload\"}")
                client.getOutputStream().write(err)
                client.getOutputStream().flush()
            } catch (_: Exception) {}
        } catch (_: Exception) {
            try {
                val err = HttpBridgeProtocol.buildJsonResponse(400, "Bad Request", "{\"error\":\"bad_request\"}")
                client.getOutputStream().write(err)
                client.getOutputStream().flush()
            } catch (_: Exception) {}
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        isDestroyed.set(true)
        isLoopRunning = false
        isProjectionFgsActive = false
        mainHandler.removeCallbacksAndMessages(null)
        overlayPicker?.dismiss()
        overlayPicker = null

        TranscriptRepository.setOcrProjectionActive(false)
        TranscriptRepository.setBridgeRunning(false)
        try { bridgeServerSocket?.close() } catch (_: Exception) {}
        bridgeExecutor?.shutdownNow()

        if (::ocrHandler.isInitialized) {
            ocrHandler.removeCallbacksAndMessages(null)
            // Lepas VirtualDisplay, ImageReader, MediaProjection, dan ML Kit di thread yang sama (ocrThread)
            ocrHandler.post {
                releaseCapturePipeline()
                try { recognizer.close() } catch (_: Exception) {}
            }
        }
        if (::ocrThread.isInitialized) {
            ocrThread.quitSafely()
        }
        ocrCallbackExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
