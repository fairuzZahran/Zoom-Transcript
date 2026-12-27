package id.zoomtranscriber.huawei

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * ENGINE 2 & 3 (On-Demand Foreground Service):
 * - Hanya dijalankan saat pengguna mengaktifkan **Cadangan OCR Layar** atau **Local Browser Bridge** (opt-in),
 *   sehingga tidak menguras kuota FGS Android 15+ saat hanya memakai Auto-Caption (Engine 1).
 * - Kompatibel penuh Android 8–17 / Huawei HarmonyOS: `START_NOT_STICKY`, `onTimeout()`, `try/catch`
 *   pada `startForeground()`, `lazy` ML Kit `TextRecognizer`, `DiscardPolicy` executor anti-crash shutdown,
 *   rescaling `captureRect` otomatis saat rotasi layar, dan jeda OCR otomatis saat layar mati / bukan Zoom.
 */
class ScreenCaptureOcrService : Service() {

    companion object {
        const val ACTION_START_PROJECTION = "ACTION_START_PROJECTION"
        const val ACTION_STOP_PROJECTION = "ACTION_STOP_PROJECTION"
        const val ACTION_OPEN_PICKER = "ACTION_OPEN_PICKER"
        const val ACTION_AUTO_SNAP_BOTTOM = "ACTION_AUTO_SNAP_BOTTOM"
        const val ACTION_SCAN_ONCE = "ACTION_SCAN_ONCE"
        const val ACTION_START_BRIDGE = "ACTION_START_BRIDGE"
        const val ACTION_STOP_BRIDGE = "ACTION_STOP_BRIDGE"
        const val ACTION_STOP = "ACTION_STOP"

        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_RESULT_DATA = "EXTRA_RESULT_DATA"
        const val EXTRA_POST_ACTION = "EXTRA_POST_ACTION"

        private const val NOTIF_CHANNEL_ID = "zoom_transcriber_huawei_channel"
        private const val NOTIF_ID = 5001
        private const val OCR_POLL_INTERVAL_MS = 350L
        private const val OCR_FORCE_REFRESH_INTERVAL_MS = 2000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var ocrThread: HandlerThread
    private lateinit var ocrHandler: Handler

    // DiscardPolicy mencegah uncaught RejectedExecutionException bila ML Kit selesai saat onDestroy()
    private val ocrCallbackExecutor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        LinkedBlockingQueue(),
        { r -> Thread(r, "OcrCallbackIngestThread").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy()
    )

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensity = 0

    // Lazy init: ML Kit hanya diinisialisasi saat OCR benar-benar dipakai
    private var recognizer: TextRecognizer? = null
    private val ocrInFlight = AtomicBoolean(false)
    private val isDestroyed = AtomicBoolean(false)

    @Volatile
    private var isLoopRunning = false

    @Volatile
    private var isProjectionFgsActive = false

    @Volatile
    private var isCapturedContentVisible = true

    @Volatile
    private var isScreenInteractive = true

    @Volatile
    private var lastCropFingerprint: Long? = null

    @Volatile
    private var lastOcrSuccessMonoMs: Long = 0L

    private var bridgeServer: LocalBridgeHttpServer? = null
    private var overlayPicker: FloatingTargetPickerOverlay? = null

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> isScreenInteractive = false
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> isScreenInteractive = true
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (isDestroyed.get()) return
            ocrHandler.post {
                releaseCapturePipeline()
                TranscriptRepository.setOcrProjectionActive(false)
                isProjectionFgsActive = false
                mainHandler.post {
                    overlayPicker?.dismiss()
                    overlayPicker = null
                    if (!isDestroyed.get()) {
                        if (bridgeServer?.isRunning() == true) {
                            startForegroundCompat(withMediaProjection = false)
                        } else {
                            stopSelf()
                        }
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

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            isCapturedContentVisible = isVisible
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isLoopRunning || isDestroyed.get()) return
            if (shouldRunOcrTick()) {
                val forceRefresh = (SystemClock.elapsedRealtime() - lastOcrSuccessMonoMs) >= OCR_FORCE_REFRESH_INTERVAL_MS
                performSingleOcrTick(forceScan = forceRefresh)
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

        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenInteractive = pm?.isInteractive ?: true

        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenStateReceiver, screenFilter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenStateReceiver, screenFilter)
        }

        if (!startForegroundCompat(withMediaProjection = false)) {
            stopSelf()
            return
        }
        ocrHandler.post {
            TranscriptRepository.init(applicationContext)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent.action) {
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
                    isProjectionFgsActive = true
                    if (!startForegroundCompat(withMediaProjection = true)) {
                        isProjectionFgsActive = false
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    ocrHandler.post {
                        if (!isDestroyed.get()) {
                            setupMediaProjection(resultCode, data, postAction)
                        }
                    }
                } else {
                    stopIfIdle()
                }
            }
            ACTION_STOP_PROJECTION -> {
                ocrHandler.post {
                    releaseCapturePipeline()
                    TranscriptRepository.setOcrProjectionActive(false)
                    isProjectionFgsActive = false
                    mainHandler.post {
                        overlayPicker?.dismiss()
                        overlayPicker = null
                        stopIfIdle()
                    }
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
            ACTION_START_BRIDGE -> {
                startForegroundCompat(withMediaProjection = isProjectionFgsActive)
                startBrowserBridgeServer()
            }
            ACTION_STOP_BRIDGE -> {
                bridgeServer?.stop()
                bridgeServer = null
                stopIfIdle()
            }
            ACTION_STOP -> {
                stopSelf()
            }
            else -> {
                stopIfIdle()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        stopSelf()
    }

    private fun stopIfIdle() {
        val bridgeActive = bridgeServer?.isRunning() == true
        if (!isProjectionFgsActive && !bridgeActive) {
            stopSelf()
        } else {
            startForegroundCompat(withMediaProjection = isProjectionFgsActive)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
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

    private fun startForegroundCompat(withMediaProjection: Boolean): Boolean {
        val chan = NotificationChannel(
            NOTIF_CHANNEL_ID,
            "Zoom Caption Real-Time Scanner",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(chan)

        val contentText = when {
            withMediaProjection && bridgeServer?.isRunning() == true ->
                "OCR Layar & Local Bridge (127.0.0.1:${LocalBridgeHttpServer.DEFAULT_PORT}) aktif"
            withMediaProjection ->
                "Cadangan OCR Layar aktif (in-memory 0.35d)"
            else ->
                "Local Browser Bridge (127.0.0.1:${LocalBridgeHttpServer.DEFAULT_PORT}) aktif"
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenCaptureOcrService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopAction = Notification.Action.Builder(
            null,
            "Hentikan",
            stopIntent
        ).build()

        val notif = Notification.Builder(this, NOTIF_CHANNEL_ID)
            .setContentTitle("Zoom Caption Transcriber v5.1")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_notif_caption)
            .setContentIntent(openAppIntent)
            .addAction(stopAction)
            .setOngoing(true)
            .build()

        return try {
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
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun getCurrentScreenMetrics(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            Triple(
                bounds.width().coerceAtLeast(1),
                bounds.height().coerceAtLeast(1),
                resources.displayMetrics.densityDpi.coerceAtLeast(160)
            )
        } else {
            val realDm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(realDm)
            Triple(
                realDm.widthPixels.coerceAtLeast(1),
                realDm.heightPixels.coerceAtLeast(1),
                realDm.densityDpi.coerceAtLeast(160)
            )
        }
    }

    private fun ensureRecognizer(): TextRecognizer {
        val existing = recognizer
        if (existing != null) return existing
        val created = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer = created
        return created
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
                if (!isDestroyed.get()) stopIfIdle()
            }
            return
        }

        mediaProjection = projection
        isCapturedContentVisible = true
        projection.registerCallback(projectionCallback, ocrHandler)

        val (sw, sh, density) = getCurrentScreenMetrics()
        createInitialVirtualDisplay(projection, sw, sh, density)
        lastCropFingerprint = null
        lastOcrSuccessMonoMs = 0L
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
     * Mengubah dimensi capture tanpa memanggil `createVirtualDisplay()` ulang (syarat Android 14+),
     * sekaligus menskalakan ulang `captureRect` secara proporsional agar tidak terjepit saat rotasi.
     */
    private fun resizeVirtualDisplayInPlace(sw: Int, sh: Int, density: Int) {
        val vd = virtualDisplay ?: return
        val oldW = captureWidth
        val oldH = captureHeight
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
            captureWidth = oldW
            captureHeight = oldH
            return
        }
        oldReader?.close()

        if (oldW > 0 && oldH > 0 && (oldW != sw || oldH != sh)) {
            val prev = TranscriptRepository.captureRect
            val scaledRect = CaptureRect(
                x = ((prev.x.toDouble() / oldW) * sw).toInt().coerceIn(0, max(0, sw - 120)),
                y = ((prev.y.toDouble() / oldH) * sh).toInt().coerceIn(0, max(0, sh - 60)),
                w = ((prev.w.toDouble() / oldW) * sw).toInt().coerceIn(min(120, sw), sw),
                h = ((prev.h.toDouble() / oldH) * sh).toInt().coerceIn(min(60, sh), sh)
            )
            TranscriptRepository.updateCaptureRect(scaledRect, userLocked = TranscriptRepository.isCaptureRectUserLocked)
        }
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

    private fun shouldRunOcrTick(): Boolean {
        if (!TranscriptRepository.isRecording) return false
        if (!isScreenInteractive || !isCapturedContentVisible) return false
        if (TranscriptRepository.shouldSkipSelfOcr(TranscriptRepository.captureRect)) return false
        return true
    }

    private fun grabFullScreenBitmap(): Bitmap? {
        if (isDestroyed.get()) return null
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return null

        var paddedBmp: Bitmap? = null
        return try {
            val width = image.width
            val height = image.height
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * width
            val paddedWidth = width + rowPadding / pixelStride
            val requiredBytes = paddedWidth * height * pixelStride

            if (buffer.remaining() >= requiredBytes) {
                paddedBmp = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                paddedBmp.copyPixelsFromBuffer(buffer)
                if (rowPadding == 0) {
                    val result = paddedBmp
                    paddedBmp = null
                    result
                } else {
                    val cropped = Bitmap.createBitmap(paddedBmp, 0, 0, width, height)
                    paddedBmp.recycle()
                    paddedBmp = null
                    cropped
                }
            } else {
                // Fallback baris-per-baris untuk GPU Kirin / MediaTek yang menghilangkan padding baris terakhir
                val outBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val rowBytes = ByteArray(rowStride)
                val pixels = IntArray(width)
                buffer.rewind()
                for (y in 0 until height) {
                    val toRead = min(rowStride, buffer.remaining())
                    if (toRead < width * pixelStride) break
                    buffer.get(rowBytes, 0, toRead)
                    var srcOff = 0
                    for (x in 0 until width) {
                        val r = rowBytes[srcOff].toInt() and 0xFF
                        val g = rowBytes[srcOff + 1].toInt() and 0xFF
                        val b = rowBytes[srcOff + 2].toInt() and 0xFF
                        val a = rowBytes[srcOff + 3].toInt() and 0xFF
                        pixels[x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                        srcOff += pixelStride
                    }
                    outBmp.setPixels(pixels, 0, width, 0, y, width, 1)
                }
                outBmp
            }
        } catch (_: Exception) {
            paddedBmp?.let { if (!it.isRecycled) it.recycle() }
            null
        } catch (_: OutOfMemoryError) {
            paddedBmp?.let { if (!it.isRecycled) it.recycle() }
            null
        } finally {
            image.close()
        }
    }

    private fun performSingleOcrTick(forceScan: Boolean) {
        if (isDestroyed.get()) return
        if (TranscriptRepository.shouldSkipSelfOcr(TranscriptRepository.captureRect)) return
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

            processedBmp = try {
                CaptionImagePreprocessor.preprocessCaptionBitmapForOcr(crop)
            } finally {
                crop.recycle()
            }

            val bmpForOcr = processedBmp ?: return

            // Lewati alokasi thumbnail bila UI tidak sedang mendengar (hemat RAM/GC di background)
            if (TranscriptRepository.hasListeners()) {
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
            }

            val inputImage = InputImage.fromBitmap(bmpForOcr, 0)
            val rec = ensureRecognizer()
            handedOffToMlKit = true
            rec.process(inputImage)
                .addOnSuccessListener(ocrCallbackExecutor) { visionText ->
                    if (isDestroyed.get()) return@addOnSuccessListener
                    lastCropFingerprint = fingerprint
                    lastOcrSuccessMonoMs = SystemClock.elapsedRealtime()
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
                                        text = txt,
                                        x = box?.left ?: 0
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
                .addOnFailureListener(ocrCallbackExecutor) {
                    lastCropFingerprint = null
                }
                .addOnCompleteListener(Runnable::run) {
                    if (!bmpForOcr.isRecycled) {
                        bmpForOcr.recycle()
                    }
                    ocrInFlight.set(false)
                }
        } catch (_: Exception) {
            // Tangkap pengecualian sinkron agar ocrInFlight tidak pernah macet
        } catch (_: OutOfMemoryError) {
            // Tangkap OOM bitmap agar layanan tetap stabil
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
                    // Simpan ke SQLite di background ocrHandler (bukan Main Thread!)
                    if (!isDestroyed.get()) {
                        ocrHandler.post {
                            TranscriptRepository.updateCaptureRect(lockedRect, userLocked = true)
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
                (screenBmp.height * 0.84).toInt()
            )
        } finally {
            screenBmp.recycle()
        }
        TranscriptRepository.updateCaptureRect(snapped, userLocked = true)
        lastCropFingerprint = null
        performSingleOcrTick(forceScan = true)
    }

    private fun startBrowserBridgeServer() {
        if (bridgeServer?.isRunning() == true) return
        val freshToken = TranscriptRepository.rotateBridgeAuthToken()
        val server = LocalBridgeHttpServer(
            requestedPort = LocalBridgeHttpServer.DEFAULT_PORT,
            authToken = freshToken,
            onSyncItems = { parsedList ->
                TranscriptRepository.ingestCaptionItems(parsedList, "Zoom Web Sync")
            },
            onRunningChanged = { running ->
                TranscriptRepository.setBridgeRunning(running)
            }
        )
        if (server.start()) {
            bridgeServer = server
            startForegroundCompat(withMediaProjection = isProjectionFgsActive)
        } else {
            stopIfIdle()
        }
    }

    override fun onDestroy() {
        isDestroyed.set(true)
        isLoopRunning = false
        isProjectionFgsActive = false
        mainHandler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenStateReceiver) } catch (_: Exception) {}
        overlayPicker?.dismiss()
        overlayPicker = null

        TranscriptRepository.setOcrProjectionActive(false)
        TranscriptRepository.setBridgeRunning(false)
        bridgeServer?.stop()
        bridgeServer = null

        if (::ocrHandler.isInitialized) {
            ocrHandler.removeCallbacksAndMessages(null)
            ocrHandler.post {
                releaseCapturePipeline()
                val rec = recognizer
                recognizer = null
                ocrCallbackExecutor.execute {
                    try { rec?.close() } catch (_: Exception) {}
                }
                ocrCallbackExecutor.shutdown()
            }
        } else {
            ocrCallbackExecutor.shutdown()
        }
        if (::ocrThread.isInitialized) {
            ocrThread.quitSafely()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
