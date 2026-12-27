package id.zoomtranscriber.huawei

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pusat sinkronisasi real-time antara ke-3 Engine (Accessibility UIA, Screen Capture OCR, Browser Bridge)
 * dengan SQLite Database (`HistoryDatabase`), mesin pemotong percakapan (`TranscriptTurnEngine`),
 * dan UI (`MainActivity` + `FloatingMiniWindow`).
 * - Lock-free read cache (`itemsSnapshotCache`) agar UI thread tidak pernah terblokir penulisan SQLite.
 * - Default `isRecording = false` sampai pengguna membuka aplikasi/memulai sesi (mencegah sadap 24/7).
 * - Tidak pernah mengirim event ke UI / Floating Mini-Window saat status sedang dijeda.
 */
object TranscriptRepository {

    interface Listener {
        fun onTranscriptUpdated(
            previewSpeaker: String,
            previewText: String,
            sourceLabel: String,
            timestamp: String,
            itemsChanged: Boolean
        )
        fun onPreviewBitmapUpdated(processedBitmap: Bitmap)
        fun onCaptureRectChanged(newRect: CaptureRect)
        fun onEngineStatusChanged() {}
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val stateLock = Any()

    private val turnEngine = TranscriptTurnEngine(
        clockSec = { SystemClock.elapsedRealtime() / 1000.0 }
    )

    private var db: HistoryDatabase? = null

    /** Flag aman in-process pengganti `EXTRA_TRIGGER_PICKER` Intent extra (cegah spoofing antar-aplikasi). */
    val pendingInternalPickerRequest = AtomicBoolean(false)

    /** Token Bearer per-sesi untuk Local Browser Bridge (`127.0.0.1:18765`), dirotasi tiap kali Bridge dinyalakan. */
    @Volatile
    var bridgeAuthToken: String = HttpBridgeProtocol.generateSessionToken()
        private set

    fun rotateBridgeAuthToken(): String {
        val fresh = HttpBridgeProtocol.generateSessionToken()
        bridgeAuthToken = fresh
        return fresh
    }

    @Volatile
    var currentSessionId: Long = 1L
        private set

    @Volatile
    var currentSessionTitle: String = "Sesi Meeting"
        private set

    /** Memerlukan opt-in eksplisit pengguna (diaktifkan dari UI aplikasi / tombol Play). */
    @Volatile
    var isRecording: Boolean = false

    @Volatile
    var captureRect: CaptureRect = CaptureRect(240, 820, 1100, 210)
        private set

    @Volatile
    var isCaptureRectUserLocked: Boolean = false
        private set

    @Volatile
    var isAccessibilityActive: Boolean = false
        private set

    @Volatile
    var isOcrProjectionActive: Boolean = false
        private set

    @Volatile
    var isBridgeRunning: Boolean = false
        private set

    @Volatile
    var isMainActivityForeground: Boolean = false
        private set

    @Volatile
    var isMainActivityMultiWindow: Boolean = false
        private set

    @Volatile
    var mainActivityWindowRect: CaptureRect? = null
        private set

    @Volatile
    private var lastZoomVisibleMonoMs: Long = 0L

    @Volatile
    private var itemsSnapshotCache: List<CaptionItem> = emptyList()

    fun init(context: Context) {
        synchronized(stateLock) {
            if (db == null) {
                val database = HistoryDatabase(context.applicationContext)
                db = database
                val dm = context.resources.displayMetrics
                val sw = dm.widthPixels
                val sh = dm.heightPixels
                val defaultRect = CaptureRect(
                    x = (sw * 0.19).toInt(),
                    y = (sh * 0.76).toInt(),
                    w = (sw * 0.64).toInt(),
                    h = (sh * 0.17).toInt()
                )
                captureRect = database.getCaptureRect(defaultRect)

                val sessions = database.listSessions()
                if (sessions.isNotEmpty() && sessions.first().itemCount == 0) {
                    currentSessionId = sessions.first().id
                    currentSessionTitle = sessions.first().title
                } else {
                    currentSessionId = database.createSession()
                    val updated = database.listSessions()
                    currentSessionTitle = updated.firstOrNull()?.title ?: "Sesi Meeting"
                }
                val loaded = database.getSessionItems(currentSessionId)
                turnEngine.loadItems(loaded)
                itemsSnapshotCache = turnEngine.snapshot()
            }
        }
    }

    fun isInitialized(): Boolean = db != null

    fun addListener(l: Listener) {
        listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun hasListeners(): Boolean = listeners.isNotEmpty()

    fun getItemsSnapshot(): List<CaptionItem> = itemsSnapshotCache

    fun hasItems(): Boolean = itemsSnapshotCache.isNotEmpty()

    fun listSessions(searchQuery: String = ""): List<SessionRecord> {
        val database = db ?: return emptyList()
        return database.listSessions(searchQuery)
    }

    fun switchSession(sessionId: Long, title: String) {
        synchronized(stateLock) {
            val database = db ?: return
            currentSessionId = sessionId
            currentSessionTitle = title
            val loaded = database.getSessionItems(sessionId)
            turnEngine.loadItems(loaded)
            itemsSnapshotCache = turnEngine.snapshot()
        }
    }

    fun createAndSelectSession(title: String): Long {
        synchronized(stateLock) {
            val database = db ?: return currentSessionId
            val newId = database.createSession(title)
            currentSessionId = newId
            currentSessionTitle = title.trim().take(120)
            turnEngine.clear()
            itemsSnapshotCache = emptyList()
            return newId
        }
    }

    fun renameCurrentSession(newTitle: String) {
        synchronized(stateLock) {
            val database = db ?: return
            val clean = newTitle.trim().take(120)
            currentSessionTitle = clean
            database.renameSession(currentSessionId, clean)
        }
    }

    fun deleteCurrentSession(): Pair<Long, String> {
        synchronized(stateLock) {
            val database = db ?: return (currentSessionId to currentSessionTitle)
            database.deleteSession(currentSessionId)
            val rem = database.listSessions()
            if (rem.isNotEmpty()) {
                currentSessionId = rem.first().id
                currentSessionTitle = rem.first().title
            } else {
                currentSessionId = database.createSession()
                val fresh = database.listSessions()
                currentSessionTitle = fresh.firstOrNull()?.title ?: "Sesi Meeting"
            }
            val loaded = database.getSessionItems(currentSessionId)
            turnEngine.loadItems(loaded)
            itemsSnapshotCache = turnEngine.snapshot()
            return currentSessionId to currentSessionTitle
        }
    }

    fun clearCurrentSession() {
        synchronized(stateLock) {
            val database = db ?: return
            database.clearSessionItems(currentSessionId)
            turnEngine.clear()
            itemsSnapshotCache = emptyList()
        }
    }

    fun renameSpeakerInCurrentSession(oldSpeaker: String, newSpeaker: String) {
        synchronized(stateLock) {
            val database = db ?: return
            val clean = newSpeaker.trim().take(80)
            val newInit = CaptionParser.getInitials(clean)
            database.renameSpeakerInSession(currentSessionId, oldSpeaker, clean, newInit)
            val loaded = database.getSessionItems(currentSessionId)
            turnEngine.loadItems(loaded)
            itemsSnapshotCache = turnEngine.snapshot()
        }
    }

    fun markZoomWindowVisible() {
        lastZoomVisibleMonoMs = SystemClock.elapsedRealtime()
    }

    fun isZoomRecentlyVisible(windowMs: Long = 10_000L): Boolean {
        val last = lastZoomVisibleMonoMs
        if (last <= 0L) return false
        return (SystemClock.elapsedRealtime() - last) <= windowMs
    }

    fun setAccessibilityActive(active: Boolean) {
        if (isAccessibilityActive != active) {
            isAccessibilityActive = active
            notifyEngineStatusChanged()
        }
    }

    fun setOcrProjectionActive(active: Boolean) {
        if (isOcrProjectionActive != active) {
            isOcrProjectionActive = active
            notifyEngineStatusChanged()
        }
    }

    fun setBridgeRunning(running: Boolean) {
        if (isBridgeRunning != running) {
            isBridgeRunning = running
            notifyEngineStatusChanged()
        }
    }

    fun setMainActivityVisibility(
        foreground: Boolean,
        multiWindow: Boolean,
        windowRect: CaptureRect?
    ) {
        isMainActivityForeground = foreground
        isMainActivityMultiWindow = multiWindow
        mainActivityWindowRect = if (foreground) windowRect else null
    }

    /**
     * Mencegah OCR membaca tampilan Zoom Transcriber sendiri (self-OCR feedback loop).
     * - Layar penuh (HP): selalu jeda OCR saat `MainActivity` berada di depan.
     * - Split-screen (tablet/HP): hanya lewati jika kotak `targetRect` bertumpuk >= 35% dengan jendela aplikasi ini.
     */
    fun shouldSkipSelfOcr(targetRect: CaptureRect): Boolean {
        if (!isMainActivityForeground) return false
        if (!isMainActivityMultiWindow) return true
        val selfRect = mainActivityWindowRect ?: return false
        return CaptionImageMath.isRectOverlapping(targetRect, selfRect, minOverlapRatio = 0.35)
    }

    private fun notifyEngineStatusChanged() {
        mainHandler.post {
            listeners.forEach { it.onEngineStatusChanged() }
        }
    }

    fun updateCaptureRect(rect: CaptureRect, userLocked: Boolean = true) {
        synchronized(stateLock) {
            captureRect = rect
            if (userLocked) {
                isCaptureRectUserLocked = true
            }
            db?.saveCaptureRect(rect)
        }
        mainHandler.post {
            listeners.forEach { it.onCaptureRectChanged(rect) }
        }
    }

    fun notifyProcessedBitmap(bmp: Bitmap) {
        if (listeners.isEmpty()) {
            if (!bmp.isRecycled) bmp.recycle()
            return
        }
        mainHandler.post {
            if (listeners.isEmpty()) {
                if (!bmp.isRecycled) bmp.recycle()
                return@post
            }
            listeners.forEach { it.onPreviewBitmapUpdated(bmp) }
        }
    }

    /**
     * Memasukkan batch caption baru melalui `TranscriptTurnEngine` & menyimpannya secara atomik di SQLite.
     * Menolak mutasi maupun siaran UI apabila `isRecording == false` (cegah overlay spoofing).
     */
    fun ingestCaptionItems(detectedItems: List<ParsedCaption>, sourceLabel: String) {
        if (!isRecording || detectedItems.isEmpty()) return
        val database = db ?: return

        val nowTime = LocalTime.now().format(timeFmt)
        val nowEpochSec = System.currentTimeMillis() / 1000.0
        var changed = false
        var latestEventItem: CaptionItem? = null

        synchronized(stateLock) {
            if (!isRecording) return
            val events = database.runInTransaction {
                turnEngine.ingest(
                    sessionId = currentSessionId,
                    detectedItems = detectedItems,
                    sourceLabel = sourceLabel,
                    timestampStr = nowTime,
                    wallEpochSec = nowEpochSec,
                    onInsert = { spk, init, txt, ts ->
                        database.addItem(currentSessionId, spk, init, txt, ts)
                    },
                    onUpdate = { updated ->
                        database.updateItem(
                            updated.id,
                            currentSessionId,
                            updated.speaker,
                            updated.initials,
                            updated.text
                        )
                    }
                )
            }
            if (events.isEmpty()) return
            changed = events.any { it.action != TurnAction.IGNORED }
            if (changed) {
                itemsSnapshotCache = turnEngine.snapshot()
            }
            latestEventItem = events.lastOrNull()?.item
        }

        val latest = latestEventItem ?: return
        val finalChanged = changed
        mainHandler.post {
            listeners.forEach {
                it.onTranscriptUpdated(
                    previewSpeaker = latest.speaker,
                    previewText = latest.text,
                    sourceLabel = sourceLabel,
                    timestamp = latest.timestamp,
                    itemsChanged = finalChanged
                )
            }
        }
    }
}
