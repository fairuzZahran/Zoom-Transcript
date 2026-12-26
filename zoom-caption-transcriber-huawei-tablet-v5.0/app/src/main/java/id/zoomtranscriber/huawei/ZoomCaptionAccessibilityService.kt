package id.zoomtranscriber.huawei

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * ENGINE 1 (Tanpa OCR / Zero-Lag untuk HP Android & Tablet Huawei):
 * Membaca langsung komponen teks Closed Caption / Live Transcript dari aplikasi Zoom Android
 * (`us.zoom.videomeetings`), Zoom Web, maupun Live Caption bawaan Android.
 * Mendukung mode Split-Screen / Multi-Window (memindai seluruh `windows`) dengan debouncing
 * 180ms, pengecualian eksplisit terhadap package aplikasi sendiri, serta penulisan SQLite di background.
 */
class ZoomCaptionAccessibilityService : AccessibilityService() {

    companion object {
        private const val DEBOUNCE_DELAY_MS = 180L
        private const val MAX_TRAVERSAL_DEPTH = 28
    }

    private val zoomPackages = setOf(
        "us.zoom.videomeetings",
        "us.zoom.zpcontroller",
        "com.google.android.as", // Android Live Caption (opsional bila dipakai dengan TWS)
        "com.huawei.browser",
        "com.kiwibrowser.browser",
        "com.lemurbrowser.exts",
        "com.android.chrome"
    )

    private val browserPackages = setOf(
        "com.huawei.browser",
        "com.kiwibrowser.browser",
        "com.lemurbrowser.exts",
        "com.android.chrome"
    )

    private val uiBlacklistTexts = setOf(
        "mute", "unmute", "start video", "stop video", "share", "participants",
        "more", "leave", "end", "chat", "reactions", "security", "audio",
        "bisukan", "suarakan", "peserta", "lainnya", "keluar", "bagikan"
    )

    private val handler = Handler(Looper.getMainLooper())
    private val ingestExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AccessibilityIngestThread").apply { isDaemon = true }
    }
    private var scanPending = false

    private val scanRunnable = Runnable {
        scanPending = false
        if (!TranscriptRepository.isRecording) return@Runnable
        scanCandidateWindows()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        ingestExecutor.execute {
            TranscriptRepository.init(applicationContext)
            TranscriptRepository.setAccessibilityActive(true)
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        handler.removeCallbacks(scanRunnable)
        scanPending = false
        TranscriptRepository.setAccessibilityActive(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        scanPending = false
        TranscriptRepository.setAccessibilityActive(false)
        ingestExecutor.shutdown()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !TranscriptRepository.isRecording) return
        val pkg = event.packageName?.toString() ?: return
        if (!isSupportedPackage(pkg)) return

        if (!scanPending) {
            scanPending = true
            handler.postDelayed(scanRunnable, DEBOUNCE_DELAY_MS)
        }
    }

    private fun isSupportedPackage(pkg: String): Boolean {
        // Wajib kecualikan package sendiri (`id.zoomtranscriber.huawei` mengandung kata "zoom")
        if (pkg == packageName) return false
        return pkg in zoomPackages || pkg.contains("zoom", ignoreCase = true)
    }

    private fun scanCandidateWindows() {
        val extractedLines = mutableListOf<OcrLine>()
        var scannedAnyWindow = false

        // Prioritaskan daftar windows agar mode Split-Screen / Multi-Window tetap menangkap Zoom walau tidak fokus
        val windowList = try {
            windows
        } catch (_: Exception) {
            null
        }

        if (!windowList.isNullOrEmpty()) {
            for (win in windowList) {
                val root = try {
                    win.root
                } catch (_: Exception) {
                    null
                } ?: continue

                try {
                    val pkg = root.packageName?.toString() ?: ""
                    if (isSupportedPackage(pkg)) {
                        scannedAnyWindow = true
                        val isBrowser = pkg in browserPackages
                        val isLiveCaption = pkg == "com.google.android.as"
                        traverseCaptionNodes(root, isBrowser, isLiveCaption, 0, extractedLines)
                    }
                } finally {
                    safeRecycle(root)
                }
            }
        }

        // Fallback jika `windows` kosong pada beberapa perangkat EMUI/HarmonyOS lama
        if (!scannedAnyWindow) {
            val activeRoot = rootInActiveWindow ?: return
            try {
                val pkg = activeRoot.packageName?.toString() ?: ""
                if (isSupportedPackage(pkg)) {
                    val isBrowser = pkg in browserPackages
                    val isLiveCaption = pkg == "com.google.android.as"
                    traverseCaptionNodes(activeRoot, isBrowser, isLiveCaption, 0, extractedLines)
                }
            } finally {
                safeRecycle(activeRoot)
            }
        }

        if (extractedLines.isNotEmpty() && !ingestExecutor.isShutdown) {
            val linesSnapshot = extractedLines.toList()
            ingestExecutor.execute {
                val parsed = CaptionParser.parseOcrLinesToItems(linesSnapshot)
                if (parsed.isNotEmpty()) {
                    TranscriptRepository.ingestCaptionItems(parsed, "Direct UI Reader")
                }
            }
        }
    }

    private fun traverseCaptionNodes(
        node: AccessibilityNodeInfo?,
        isBrowser: Boolean,
        isLiveCaption: Boolean,
        depth: Int,
        out: MutableList<OcrLine>
    ) {
        if (node == null || depth > MAX_TRAVERSAL_DEPTH) return

        val viewId = node.viewIdResourceName ?: ""
        val clsName = node.className?.toString() ?: ""
        val rawText = node.text?.toString()?.trim() ?: ""

        // Abaikan tombol, kolom input, dan elemen non-teks yang bukan subtitle
        val isInteractiveInput = clsName.endsWith("Button") ||
            clsName.endsWith("EditText") ||
            clsName.endsWith("ImageButton")

        val isCaptionId = viewId.contains("caption", ignoreCase = true) ||
            viewId.contains("subtitle", ignoreCase = true) ||
            viewId.contains("transcript", ignoreCase = true) ||
            viewId.contains("cc_", ignoreCase = true) ||
            viewId.contains("live_caption", ignoreCase = true)

        if (!isInteractiveInput && rawText.length >= 2) {
            val lowerText = rawText.lowercase()
            if (lowerText !in uiBlacklistTexts && !rawText.startsWith("http://") && !rawText.startsWith("https://")) {
                val isTextNode = isCaptionId || clsName.endsWith("TextView") || (isBrowser && clsName.endsWith("View"))
                if (isTextNode) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (rect.width() > 20 && rect.height() > 10) {
                        val lock = TranscriptRepository.captureRect
                        val insideLockedBox = rect.centerY() in lock.y..(lock.y + lock.h) &&
                            rect.centerX() in lock.x..(lock.x + lock.w)

                        val shouldCapture = if (isLiveCaption) {
                            isCaptionId || clsName.endsWith("TextView")
                        } else {
                            isCaptionId || insideLockedBox
                        }

                        if (shouldCapture) {
                            out.add(
                                OcrLine(
                                    y = rect.top,
                                    h = rect.height().coerceAtLeast(16),
                                    text = rawText
                                )
                            )
                        }
                    }
                }
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            try {
                traverseCaptionNodes(child, isBrowser, isLiveCaption, depth + 1, out)
            } finally {
                safeRecycle(child)
            }
        }
    }

    private fun safeRecycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            try {
                node.recycle()
            } catch (_: Exception) {}
        }
    }

    override fun onInterrupt() {
        handler.removeCallbacks(scanRunnable)
        scanPending = false
    }
}
