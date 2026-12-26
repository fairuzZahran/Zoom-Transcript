package id.zoomtranscriber.huawei

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Pusat sinkronisasi real-time antara ke-3 Engine (Accessibility UIA, Screen Capture OCR, Browser Bridge)
 * dengan SQLite Database dan UI (MainActivity + Floating Overlay Window).
 * Seluruh mutasi daftar item dan sesi dilindungi lock agar aman diakses lintas thread.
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

    private const val EVOLVING_UTTERANCE_WINDOW_SECONDS = 45.0

    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.getDefault())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val stateLock = Any()

    lateinit var db: HistoryDatabase
        private set

    @Volatile
    var currentSessionId: Long = 1L
        private set

    @Volatile
    var currentSessionTitle: String = "Sesi Meeting"
        private set

    @Volatile
    var isRecording: Boolean = true

    @Volatile
    var captureRect: CaptureRect = CaptureRect(240, 820, 1100, 210)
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

    private var internalItems: MutableList<CaptionItem> = mutableListOf()

    fun init(context: Context) {
        synchronized(stateLock) {
            if (!::db.isInitialized) {
                db = HistoryDatabase(context)
                val dm = context.resources.displayMetrics
                val sw = dm.widthPixels
                val sh = dm.heightPixels
                val defaultRect = CaptureRect(
                    x = (sw * 0.19).toInt(),
                    y = (sh * 0.76).toInt(),
                    w = (sw * 0.64).toInt(),
                    h = (sh * 0.17).toInt()
                )
                captureRect = db.getCaptureRect(defaultRect)

                val sessions = db.listSessions()
                if (sessions.isNotEmpty() && sessions.first().itemCount == 0) {
                    currentSessionId = sessions.first().id
                    currentSessionTitle = sessions.first().title
                } else {
                    currentSessionId = db.createSession()
                    val updated = db.listSessions()
                    currentSessionTitle = updated.firstOrNull()?.title ?: "Sesi Meeting"
                }
                internalItems = db.getSessionItems(currentSessionId)
            }
        }
    }

    fun addListener(l: Listener) {
        listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun getItemsSnapshot(): List<CaptionItem> {
        synchronized(stateLock) {
            return internalItems.map { it.copy() }
        }
    }

    fun hasItems(): Boolean {
        synchronized(stateLock) {
            return internalItems.isNotEmpty()
        }
    }

    fun switchSession(sessionId: Long, title: String) {
        synchronized(stateLock) {
            if (!::db.isInitialized) return
            currentSessionId = sessionId
            currentSessionTitle = title
            internalItems = db.getSessionItems(sessionId)
        }
    }

    fun createAndSelectSession(title: String): Long {
        synchronized(stateLock) {
            val newId = db.createSession(title)
            currentSessionId = newId
            currentSessionTitle = title
            internalItems = mutableListOf()
            return newId
        }
    }

    fun renameCurrentSession(newTitle: String) {
        synchronized(stateLock) {
            currentSessionTitle = newTitle
            db.renameSession(currentSessionId, newTitle)
        }
    }

    fun deleteCurrentSession(): Pair<Long, String> {
        synchronized(stateLock) {
            db.deleteSession(currentSessionId)
            val rem = db.listSessions()
            if (rem.isNotEmpty()) {
                currentSessionId = rem.first().id
                currentSessionTitle = rem.first().title
            } else {
                currentSessionId = db.createSession()
                val fresh = db.listSessions()
                currentSessionTitle = fresh.firstOrNull()?.title ?: "Sesi Meeting"
            }
            internalItems = db.getSessionItems(currentSessionId)
            return currentSessionId to currentSessionTitle
        }
    }

    fun clearCurrentSession() {
        synchronized(stateLock) {
            db.clearSessionItems(currentSessionId)
            internalItems.clear()
        }
    }

    fun renameSpeakerInCurrentSession(oldSpeaker: String, newSpeaker: String) {
        synchronized(stateLock) {
            val newInit = CaptionParser.getInitials(newSpeaker)
            db.renameSpeakerInSession(currentSessionId, oldSpeaker, newSpeaker, newInit)
            internalItems = db.getSessionItems(currentSessionId)
        }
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

    private fun notifyEngineStatusChanged() {
        mainHandler.post {
            listeners.forEach { it.onEngineStatusChanged() }
        }
    }

    fun updateCaptureRect(rect: CaptureRect) {
        synchronized(stateLock) {
            captureRect = rect
            if (::db.isInitialized) {
                db.saveCaptureRect(rect)
            }
        }
        mainHandler.post {
            listeners.forEach { it.onCaptureRectChanged(rect) }
        }
    }

    fun notifyProcessedBitmap(bmp: Bitmap) {
        mainHandler.post {
            listeners.forEach { it.onPreviewBitmapUpdated(bmp) }
        }
    }

    /**
     * Port 1:1 dari `ingest_caption_items` pada `app_desktop.py`, ditingkatkan dengan:
     * - Thread safety penuh & time-window 45 detik agar kalimat baru tidak menimpa kalimat lama.
     * - Persistensi DB saat nama pembicara teridentifikasi walaupun teks belum berubah.
     */
    fun ingestCaptionItems(detectedItems: List<ParsedCaption>, sourceLabel: String) {
        if (detectedItems.isEmpty() || !::db.isInitialized) return

        val nowTime = LocalTime.now().format(timeFmt)
        val nowEpochSec = System.currentTimeMillis() / 1000.0
        var changed = false

        synchronized(stateLock) {
            if (isRecording) {
                for (det in detectedItems) {
                    val spk = det.speaker.ifBlank { "Pembicara" }
                    val init = det.initials.ifBlank { CaptionParser.getInitials(spk) }
                    val txt = det.text.trim()
                    if (txt.length < 2) continue

                    // Cek 5 item terakhir dalam jendela waktu 45 detik apakah ini kelanjutan kalimat berjalan
                    var matchedExisting: CaptionItem? = null
                    val tail = internalItems.takeLast(5).asReversed()
                    for (recent in tail) {
                        val elapsedSec = nowEpochSec - recent.createdAt
                        if (elapsedSec > EVOLVING_UTTERANCE_WINDOW_SECONDS) continue

                        val sameSpk = (
                            recent.speaker.equals(spk, ignoreCase = true) ||
                                recent.speaker == "Pembicara" ||
                                spk == "Pembicara"
                            )
                        if (sameSpk && CaptionParser.isSameEvolvingUtterance(recent.text, txt)) {
                            matchedExisting = recent
                            break
                        }
                    }

                    if (matchedExisting != null) {
                        var needsDbUpdate = false
                        if (matchedExisting.speaker == "Pembicara" && spk != "Pembicara") {
                            matchedExisting.speaker = spk
                            matchedExisting.initials = init
                            needsDbUpdate = true
                        }
                        if (matchedExisting.text != txt) {
                            val existingNorm = CaptionParser.normalizeForMatch(matchedExisting.text)
                            val newNorm = CaptionParser.normalizeForMatch(txt)
                            // Hindari pemotongan (truncation) bila flicker OCR sementara lebih pendek dari teks lama
                            val isShorterPrefixRegression =
                                txt.length < matchedExisting.text.length && existingNorm.startsWith(newNorm)
                            if (!isShorterPrefixRegression) {
                                matchedExisting.text = txt
                                needsDbUpdate = true
                            }
                        }
                        if (needsDbUpdate) {
                            matchedExisting.createdAt = nowEpochSec
                            db.updateItem(
                                matchedExisting.id,
                                currentSessionId,
                                matchedExisting.speaker,
                                matchedExisting.initials,
                                matchedExisting.text
                            )
                            changed = true
                        }
                    } else {
                        val newId = db.addItem(currentSessionId, spk, init, txt, nowTime)
                        internalItems.add(
                            CaptionItem(
                                id = newId,
                                sessionId = currentSessionId,
                                speaker = spk,
                                initials = init,
                                text = txt,
                                timestamp = nowTime,
                                createdAt = nowEpochSec
                            )
                        )
                        changed = true
                    }
                }
            }
        }

        val latest = detectedItems.last()
        val finalChanged = changed
        mainHandler.post {
            listeners.forEach {
                it.onTranscriptUpdated(
                    previewSpeaker = latest.speaker,
                    previewText = latest.text,
                    sourceLabel = sourceLabel,
                    timestamp = nowTime,
                    itemsChanged = finalChanged
                )
            }
        }
    }
}
