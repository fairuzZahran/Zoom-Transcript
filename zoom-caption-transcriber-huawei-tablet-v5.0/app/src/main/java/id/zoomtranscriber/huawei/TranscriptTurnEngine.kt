package id.zoomtranscriber.huawei

import kotlin.math.max

enum class TurnAction {
    IGNORED,
    INSERTED,
    UPDATED
}

data class TurnEvent(
    val action: TurnAction,
    val item: CaptionItem
)

/**
 * Mesin pemotong & penggabung giliran percakapan (Turn-Cutting Engine) murni JVM tanpa dependensi Android.
 * Menangani:
 * 1. **Anti-spam caption statis**: caption yang diam di layar >8s / >25s tetap terdeteksi sebagai `EXACT`
 *    heartbeat (`lastSeenAtSec` diperbarui) sehingga tidak pernah membanjiri DB dengan duplikat.
 * 2. **Sliding-window stitching**: saat monolog panjang ter-scroll di kotak caption Zoom, bagian baru
 *    disambung ke kalimat utuh tanpa menghapus kata awal; pemotongan paragraf otomatis terjadi di
 *    batas kalimat bila giliran melebihi `MAX_TURN_WORDS` atau `MAX_TURN_DURATION_SEC`.
 * 3. **Prioritas lintas-engine**: `Zoom Web Sync (3) > Auto Caption (2) > Live OCR (1)` agar OCR
 *    kotor tidak menimpa teks bersih Accessibility dalam jendela 3,5 detik.
 * 4. **Pengenalan varian pembicara**: `Fairuz Zahran (Host)` ↔ `Fairuz Zahran` ↔ `FZ`.
 */
class TranscriptTurnEngine(
    private val clockSec: () -> Double = { System.nanoTime() / 1_000_000_000.0 }
) {
    companion object {
        const val EVOLVING_UTTERANCE_WINDOW_SECONDS = 25.0
        const val SENTENCE_END_CUT_SECONDS = 8.0
        const val MAX_TURN_DURATION_SECONDS = 48.0
        const val MAX_TURN_WORDS = 60
        const val HIGHER_SOURCE_PROTECTION_SECONDS = 3.5

        fun sourcePriorityFor(sourceLabel: String): Int {
            return when {
                sourceLabel.contains("Web", ignoreCase = true) ||
                    sourceLabel.contains("Bridge", ignoreCase = true) -> 3
                sourceLabel.contains("Auto", ignoreCase = true) ||
                    sourceLabel.contains("Accessibility", ignoreCase = true) -> 2
                else -> 1
            }
        }
    }

    private data class ItemRuntimeMeta(
        val firstCreatedAtSec: Double,
        var lastUpdatedAtSec: Double,
        var lastSeenAtSec: Double,
        var sourcePriority: Int,
        var normalizedText: String
    )

    private val items: MutableList<CaptionItem> = mutableListOf()
    private val metaById: MutableMap<Long, ItemRuntimeMeta> = mutableMapOf()
    private var nextSyntheticId: Long = 1L

    fun loadItems(initialItems: List<CaptionItem>) {
        items.clear()
        metaById.clear()
        val now = clockSec()
        for (item in initialItems) {
            val copy = item.copy()
            items.add(copy)
            // Item lama dari sesi sebelumnya diberi cap waktu lampau agar tidak tersambung dengan rapat baru
            metaById[copy.id] = ItemRuntimeMeta(
                firstCreatedAtSec = now - EVOLVING_UTTERANCE_WINDOW_SECONDS - 10.0,
                lastUpdatedAtSec = now - EVOLVING_UTTERANCE_WINDOW_SECONDS - 10.0,
                lastSeenAtSec = now - EVOLVING_UTTERANCE_WINDOW_SECONDS - 10.0,
                sourcePriority = 2,
                normalizedText = CaptionParser.normalizeForMatch(copy.text)
            )
            if (copy.id >= nextSyntheticId) {
                nextSyntheticId = copy.id + 1L
            }
        }
    }

    fun snapshot(): List<CaptionItem> = items.map { it.copy() }

    fun size(): Int = items.size

    fun isEmpty(): Boolean = items.isEmpty()

    fun clear() {
        items.clear()
        metaById.clear()
    }

    /**
     * Memproses daftar `ParsedCaption` yang baru ditangkap dalam satu tick.
     * Callback `onInsert` menghasilkan ID permanen (mis. dari SQLite) dan `onUpdate` menyimpan pembaruan.
     */
    fun ingest(
        sessionId: Long,
        detectedItems: List<ParsedCaption>,
        sourceLabel: String,
        timestampStr: String,
        wallEpochSec: Double,
        onInsert: (speaker: String, initials: String, text: String, timestamp: String) -> Long = { _, _, _, _ -> nextSyntheticId++ },
        onUpdate: (item: CaptionItem) -> Unit = {}
    ): List<TurnEvent> {
        if (detectedItems.isEmpty()) return emptyList()

        val nowMono = clockSec()
        val incomingPriority = sourcePriorityFor(sourceLabel)
        val events = mutableListOf<TurnEvent>()

        for (det in detectedItems) {
            val spk = det.speaker.ifBlank { "Pembicara" }.take(80)
            val init = det.initials.ifBlank { CaptionParser.getInitials(spk) }.take(4)
            val txt = det.text.trim().take(2000)
            if (txt.length < 2 || CaptionParser.isSelfUiNoise(txt)) continue

            val newNorm = CaptionParser.normalizeForMatch(txt)
            if (newNorm.isEmpty()) continue

            val tail = items.takeLast(6).asReversed()

            // FASE 1: Cek exact match pada viewport aktif (mencegah spam duplikat saat caption diam >8s / >25s)
            val staticDuplicate = tail.firstOrNull { recent ->
                val meta = metaById[recent.id]
                val recentNorm = meta?.normalizedText ?: CaptionParser.normalizeForMatch(recent.text)
                recentNorm == newNorm && isSpeakerCompatible(recent, spk, strictForCompleted = false)
            }
            if (staticDuplicate != null) {
                val meta = metaById.getOrPut(staticDuplicate.id) {
                    ItemRuntimeMeta(nowMono, nowMono, nowMono, incomingPriority, newNorm)
                }
                meta.lastSeenAtSec = nowMono
                // Bila nama pembicara baru jauh lebih lengkap (mis. "Pembicara" -> "Fairuz Zahran"), perbarui nama
                val betterSpk = CaptionParser.pickBetterSpeakerName(staticDuplicate.speaker, spk)
                if (betterSpk != staticDuplicate.speaker) {
                    staticDuplicate.speaker = betterSpk
                    staticDuplicate.initials = CaptionParser.getInitials(betterSpk)
                    onUpdate(staticDuplicate)
                    events.add(TurnEvent(TurnAction.UPDATED, staticDuplicate.copy()))
                } else {
                    events.add(TurnEvent(TurnAction.IGNORED, staticDuplicate.copy()))
                }
                continue
            }

            // FASE 2: Cek kelanjutan kalimat berjalan / koreksi ASR / sliding-window overlap dalam jendela waktu adaptif
            var matchedExisting: CaptionItem? = null
            var matchedResult = UtteranceMatch(UtteranceMatchKind.NONE)

            for (recent in tail) {
                val meta = metaById.getOrPut(recent.id) {
                    ItemRuntimeMeta(nowMono, nowMono, nowMono, incomingPriority, CaptionParser.normalizeForMatch(recent.text))
                }
                val elapsedSinceUpdate = max(0.0, nowMono - meta.lastUpdatedAtSec)
                val endsWithSentencePunct = CaptionParser.endsWithTerminalPunctuation(recent.text)
                val maxWindow = if (endsWithSentencePunct) {
                    SENTENCE_END_CUT_SECONDS
                } else {
                    EVOLVING_UTTERANCE_WINDOW_SECONDS
                }
                if (elapsedSinceUpdate > maxWindow) continue

                if (!isSpeakerCompatible(recent, spk, strictForCompleted = endsWithSentencePunct)) continue

                val match = CaptionParser.classifyUtteranceMatch(recent.text, txt)
                if (match.kind != UtteranceMatchKind.NONE) {
                    // Bila giliran sudah sangat panjang (>60 kata atau >48 detik) dan ada batas kalimat, potong giliran baru
                    val turnAge = max(0.0, nowMono - meta.firstCreatedAtSec)
                    val wordCount = recent.text.split(' ').count { it.isNotBlank() }
                    val shouldSplitLongTurn = (wordCount >= MAX_TURN_WORDS || turnAge >= MAX_TURN_DURATION_SECONDS) &&
                        endsWithSentencePunct &&
                        match.kind == UtteranceMatchKind.SLIDING_OVERLAP
                    if (shouldSplitLongTurn) {
                        continue
                    }
                    matchedExisting = recent
                    matchedResult = match
                    break
                }
            }

            if (matchedExisting != null) {
                val meta = metaById.getOrPut(matchedExisting.id) {
                    ItemRuntimeMeta(nowMono, nowMono, nowMono, incomingPriority, CaptionParser.normalizeForMatch(matchedExisting.text))
                }
                meta.lastSeenAtSec = nowMono

                var needsUpdate = false
                val betterSpk = CaptionParser.pickBetterSpeakerName(matchedExisting.speaker, spk)
                if (betterSpk != matchedExisting.speaker) {
                    matchedExisting.speaker = betterSpk
                    matchedExisting.initials = CaptionParser.getInitials(betterSpk)
                    needsUpdate = true
                }

                val candidateText = when (matchedResult.kind) {
                    UtteranceMatchKind.SLIDING_OVERLAP -> {
                        CaptionParser.stitchSlidingUtterance(
                            existingText = matchedExisting.text,
                            newText = txt,
                            overlapWords = matchedResult.overlapWords
                        )
                    }
                    else -> txt
                }

                if (candidateText != matchedExisting.text) {
                    val existingNorm = meta.normalizedText
                    val candNorm = if (candidateText == txt) newNorm else CaptionParser.normalizeForMatch(candidateText)
                    val isShorterPrefixRegression =
                        candidateText.length < matchedExisting.text.length && existingNorm.startsWith(candNorm)

                    // Proteksi lintas-engine: sumber tingkat lebih rendah (OCR) tidak boleh menimpa
                    // teks bersih dari Accessibility/Bridge dalam 3.5 detik kecuali ada pertumbuhan kata substansial (+20%)
                    val recentByHigherSource =
                        incomingPriority < meta.sourcePriority &&
                            (nowMono - meta.lastUpdatedAtSec) <= HIGHER_SOURCE_PROTECTION_SECONDS
                    val existingWordsCount = existingNorm.split(' ').count { it.isNotEmpty() }
                    val candWordsCount = candNorm.split(' ').count { it.isNotEmpty() }
                    val substantialGrowth = candWordsCount >= max(existingWordsCount + 2, (existingWordsCount * 1.2).toInt())

                    val allowTextReplace = !isShorterPrefixRegression && (!recentByHigherSource || substantialGrowth)
                    if (allowTextReplace) {
                        matchedExisting.text = candidateText
                        meta.normalizedText = candNorm
                        meta.lastUpdatedAtSec = nowMono
                        meta.sourcePriority = max(meta.sourcePriority, incomingPriority)
                        needsUpdate = true
                    }
                }

                if (needsUpdate) {
                    onUpdate(matchedExisting)
                    events.add(TurnEvent(TurnAction.UPDATED, matchedExisting.copy()))
                } else {
                    events.add(TurnEvent(TurnAction.IGNORED, matchedExisting.copy()))
                }
            } else {
                val newId = onInsert(spk, init, txt, timestampStr)
                val newItem = CaptionItem(
                    id = newId,
                    sessionId = sessionId,
                    speaker = spk,
                    initials = init,
                    text = txt,
                    timestamp = timestampStr,
                    createdAt = wallEpochSec
                )
                items.add(newItem)
                metaById[newId] = ItemRuntimeMeta(
                    firstCreatedAtSec = nowMono,
                    lastUpdatedAtSec = nowMono,
                    lastSeenAtSec = nowMono,
                    sourcePriority = incomingPriority,
                    normalizedText = newNorm
                )
                events.add(TurnEvent(TurnAction.INSERTED, newItem.copy()))
            }
        }

        return events
    }

    private fun isSpeakerCompatible(
        recent: CaptionItem,
        incomingSpeaker: String,
        strictForCompleted: Boolean
    ): Boolean {
        if (CaptionParser.areSameSpeaker(recent.speaker, incomingSpeaker)) return true
        // Jika baris lama belum punya nama ("Pembicara"), nama baru boleh memperkayanya
        if (recent.speaker == "Pembicara") return true
        // Jika masukan tidak punya nama ("Pembicara"), izinkan merge HANYA jika baris lama belum selesai (tidak diakhiri .?!)
        if (incomingSpeaker == "Pembicara") return !strictForCompleted
        return false
    }
}
