package id.zoomtranscriber.huawei

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ENGINE 1 — Auto-Caption Reader (Tanpa OCR / Zero-Lag, 100% kompatibel TWS):
 * Menangkap teks Live Captions / Closed Captions Zoom Android (`us.zoom.*`) & Android Live Caption
 * (`com.google.android.as`) secara otomatis di background `HandlerThread` (bebas jank UI):
 * - Memblokir seluruh aplikasi non-Zoom/non-LiveCaption (zero scraping browser/banking/password).
 * - Memblokir `isPassword`, `isEditable`, `!isVisibleToUser`, input interaktif, & banner sistem Zoom.
 * - Membatasi traversal maks 300 node / kedalaman 28 dan memanfaatkan `AccessibilityCaptionFilter`.
 */
class ZoomCaptionAccessibilityService : AccessibilityService() {

    companion object {
        private const val DEBOUNCE_DELAY_MS = 180L
    }

    private lateinit var scanThread: HandlerThread
    private lateinit var scanHandler: Handler
    private val scanPending = AtomicBoolean(false)
    private val isServiceAlive = AtomicBoolean(false)
    private val reusableRect = Rect()
    private val reusableWindowRect = Rect()

    private val scanRunnable = Runnable {
        scanPending.set(false)
        if (!isServiceAlive.get() || !TranscriptRepository.isRecording) return@Runnable
        scanCandidateWindows()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!::scanThread.isInitialized) {
            scanThread = HandlerThread("AccessibilityScanThread").apply { start() }
            scanHandler = Handler(scanThread.looper)
        }
        isServiceAlive.set(true)
        scanHandler.post {
            TranscriptRepository.init(applicationContext)
            TranscriptRepository.setAccessibilityActive(true)
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isServiceAlive.set(false)
        if (::scanHandler.isInitialized) {
            scanHandler.removeCallbacks(scanRunnable)
        }
        scanPending.set(false)
        TranscriptRepository.setAccessibilityActive(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isServiceAlive.set(false)
        if (::scanHandler.isInitialized) {
            scanHandler.removeCallbacksAndMessages(null)
        }
        if (::scanThread.isInitialized) {
            scanThread.quitSafely()
        }
        scanPending.set(false)
        TranscriptRepository.setAccessibilityActive(false)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !isServiceAlive.get() || !::scanHandler.isInitialized) return
        val pkg = event.packageName?.toString() ?: return
        if (!AccessibilityCaptionFilter.isSupportedPackage(pkg, packageName)) return

        if (AccessibilityCaptionFilter.isZoomApp(pkg)) {
            TranscriptRepository.markZoomWindowVisible()
        }

        if (!TranscriptRepository.isRecording) return

        // Lapis Cepat: tangkap pengumuman subtitle langsung (TYPE_ANNOUNCEMENT) bila bukan password & lolos filter sistem
        if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT && !event.isPassword) {
            val announced = event.text.joinToString(" ").trim()
            if (AccessibilityCaptionFilter.isValidAnnouncementText(announced)) {
                scanHandler.post {
                    if (!isServiceAlive.get() || !TranscriptRepository.isRecording) return@post
                    val parsed = CaptionParser.parseOcrLinesToItems(
                        listOf(OcrLine(y = 0, h = 24, text = announced, x = 0))
                    )
                    if (parsed.isNotEmpty()) {
                        TranscriptRepository.ingestCaptionItems(parsed, "Auto Caption")
                    }
                }
                return
            }
        }

        if (scanPending.compareAndSet(false, true)) {
            scanHandler.postDelayed(scanRunnable, DEBOUNCE_DELAY_MS)
        }
    }

    private fun getFullScreenBounds(): NodeBounds {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            NodeBounds(b.left, b.top, b.right, b.bottom)
        } else {
            val realDm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(realDm)
            NodeBounds(0, 0, realDm.widthPixels.coerceAtLeast(1), realDm.heightPixels.coerceAtLeast(1))
        }
    }

    private fun scanCandidateWindows() {
        val extractedLines = mutableListOf<OcrLine>()
        var scannedAnyWindow = false
        val fullBounds = getFullScreenBounds()
        val lockedRect = TranscriptRepository.captureRect
        val isLocked = TranscriptRepository.isCaptureRectUserLocked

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
                    if (AccessibilityCaptionFilter.isSupportedPackage(pkg, packageName)) {
                        scannedAnyWindow = true
                        if (AccessibilityCaptionFilter.isZoomApp(pkg)) {
                            TranscriptRepository.markZoomWindowVisible()
                        }
                        win.getBoundsInScreen(reusableWindowRect)
                        val winBounds = if (reusableWindowRect.width() > 0 && reusableWindowRect.height() > 0) {
                            NodeBounds(
                                reusableWindowRect.left,
                                reusableWindowRect.top,
                                reusableWindowRect.right,
                                reusableWindowRect.bottom
                            )
                        } else {
                            fullBounds
                        }
                        val snapshot = buildSnapshot(root, depth = 0, counter = intArrayOf(0))
                        if (snapshot != null) {
                            extractedLines.addAll(
                                AccessibilityCaptionFilter.extractLinesFromWindow(
                                    root = snapshot,
                                    packageName = pkg,
                                    windowBounds = winBounds,
                                    lockedRect = lockedRect,
                                    isCaptureRectUserLocked = isLocked
                                )
                            )
                        }
                    }
                } finally {
                    safeRecycle(root)
                }
            }
        }

        // Fallback jika `windows` kosong pada perangkat EMUI/HarmonyOS tertentu
        if (!scannedAnyWindow) {
            val activeRoot = try {
                rootInActiveWindow
            } catch (_: Exception) {
                null
            } ?: return
            try {
                val pkg = activeRoot.packageName?.toString() ?: ""
                if (AccessibilityCaptionFilter.isSupportedPackage(pkg, packageName)) {
                    if (AccessibilityCaptionFilter.isZoomApp(pkg)) {
                        TranscriptRepository.markZoomWindowVisible()
                    }
                    val snapshot = buildSnapshot(activeRoot, depth = 0, counter = intArrayOf(0))
                    if (snapshot != null) {
                        extractedLines.addAll(
                            AccessibilityCaptionFilter.extractLinesFromWindow(
                                root = snapshot,
                                packageName = pkg,
                                windowBounds = fullBounds,
                                lockedRect = lockedRect,
                                isCaptureRectUserLocked = isLocked
                            )
                        )
                    }
                }
            } finally {
                safeRecycle(activeRoot)
            }
        }

        if (extractedLines.isNotEmpty() && isServiceAlive.get() && TranscriptRepository.isRecording) {
            val parsed = CaptionParser.parseOcrLinesToItems(extractedLines)
            if (parsed.isNotEmpty()) {
                TranscriptRepository.ingestCaptionItems(parsed, "Auto Caption")
            }
        }
    }

    private fun buildSnapshot(
        node: AccessibilityNodeInfo,
        depth: Int,
        counter: IntArray
    ): AccessibilityNodeSnapshot? {
        if (depth > AccessibilityCaptionFilter.MAX_TRAVERSAL_DEPTH ||
            counter[0] >= AccessibilityCaptionFilter.MAX_VISITED_NODES
        ) {
            return null
        }
        counter[0]++

        // Hentikan segera pada node tersembunyi atau bidang sensitif
        if (!node.isVisibleToUser || node.isPassword || node.isEditable) {
            return null
        }

        node.getBoundsInScreen(reusableRect)
        val bounds = NodeBounds(
            left = reusableRect.left,
            top = reusableRect.top,
            right = reusableRect.right,
            bottom = reusableRect.bottom
        )

        val children = mutableListOf<AccessibilityNodeSnapshot>()
        val count = node.childCount
        for (i in 0 until count) {
            if (counter[0] >= AccessibilityCaptionFilter.MAX_VISITED_NODES) break
            val child = node.getChild(i) ?: continue
            try {
                val snap = buildSnapshot(child, depth + 1, counter)
                if (snap != null) children.add(snap)
            } finally {
                safeRecycle(child)
            }
        }

        return AccessibilityNodeSnapshot(
            viewId = node.viewIdResourceName ?: "",
            className = node.className?.toString() ?: "",
            text = node.text?.toString() ?: "",
            contentDescription = node.contentDescription?.toString() ?: "",
            liveRegion = node.liveRegion,
            isClickable = node.isClickable,
            isVisibleToUser = node.isVisibleToUser,
            isPassword = node.isPassword,
            isEditable = node.isEditable,
            bounds = bounds,
            children = children
        )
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
        if (::scanHandler.isInitialized) {
            scanHandler.removeCallbacks(scanRunnable)
        }
        scanPending.set(false)
    }
}
