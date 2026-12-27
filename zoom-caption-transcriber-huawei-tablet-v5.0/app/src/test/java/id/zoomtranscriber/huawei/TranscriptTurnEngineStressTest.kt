package id.zoomtranscriber.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptTurnEngineStressTest {

    @Test
    fun staticCaptionIdleSpam_60SecondsAt2Hz_remainsExactlyOneItem() {
        var nowSec = 100.0
        val engine = TranscriptTurnEngine(clockSec = { nowSec })
        var inserts = 0
        var updates = 0

        val staticCaption = ParsedCaption(
            speaker = "Fairuz Zahran",
            initials = "FZ",
            text = "Selamat pagi semuanya, kita mulai rapat evaluasi hari ini."
        )

        // Poll every 0.5s for 60 full seconds (121 ticks, well beyond 8s and 25s windows)
        for (tick in 0..120) {
            nowSec = 100.0 + tick * 0.5
            val events = engine.ingest(
                sessionId = 1L,
                detectedItems = listOf(staticCaption),
                sourceLabel = "Live OCR",
                timestampStr = "10:00:00",
                wallEpochSec = nowSec,
                onInsert = { _, _, _, _ ->
                    inserts++
                    inserts.toLong()
                },
                onUpdate = { updates++ }
            )
            assertEquals(1, events.size)
            if (tick == 0) {
                assertEquals(TurnAction.INSERTED, events[0].action)
            } else {
                assertEquals("Tick $tick must be IGNORED as static heartbeat", TurnAction.IGNORED, events[0].action)
            }
        }

        assertEquals(1, engine.size())
        assertEquals(1, inserts)
        assertEquals(0, updates)
        assertEquals(staticCaption.text, engine.snapshot()[0].text)
    }

    @Test
    fun twoMinuteSlidingWindowRollingMonologue_preservesEarlyWordsAndSplitsCleanly() {
        var nowSec = 0.0
        val engine = TranscriptTurnEngine(clockSec = { nowSec })

        // Build a 126-word continuous monologue composed of 7 distinct 18-word sentences
        val sentences = (1..7).map { s ->
            val words = (1..17).map { w -> "kalimat${s}kata${w}" } + "kalimat${s}akhir."
            words.joinToString(" ")
        }
        val allWords = sentences.joinToString(" ").split(" ")
        assertEquals(126, allWords.size)

        // Simulate Zoom scrolling viewport: 12-word window advancing by 3 words every 3 seconds (39 frames, 117s)
        val windowSize = 12
        val step = 3
        var frameIdx = 0
        var start = 0
        while (start + windowSize <= allWords.size) {
            nowSec = frameIdx * 3.0
            val viewport = allWords.subList(start, start + windowSize).joinToString(" ")
            engine.ingest(
                sessionId = 1L,
                detectedItems = listOf(ParsedCaption("Fairuz Zahran", "FZ", viewport)),
                sourceLabel = "Auto Caption",
                timestampStr = "10:%02d:%02d".format(frameIdx / 20, (frameIdx * 3) % 60),
                wallEpochSec = 1700000000.0 + nowSec
            )
            frameIdx++
            start += step
        }
        // Final tail frame covering the very last word
        if (start < allWords.size) {
            nowSec = frameIdx * 3.0
            val viewport = allWords.takeLast(windowSize).joinToString(" ")
            engine.ingest(
                sessionId = 1L,
                detectedItems = listOf(ParsedCaption("Fairuz Zahran", "FZ", viewport)),
                sourceLabel = "Auto Caption",
                timestampStr = "10:02:00",
                wallEpochSec = 1700000000.0 + nowSec
            )
        }

        assertTrue("Expected at least 35 sliding frames, ran $frameIdx", frameIdx >= 35)
        val result = engine.snapshot()

        // Must split cleanly after hitting MAX_TURN_WORDS (60) / MAX_TURN_DURATION_SECONDS (48s) at sentence boundary,
        // without degenerating into 39 fragmented turns
        assertTrue("Expected clean split into >=2 turns, got ${result.size}", result.size >= 2)
        assertTrue("Expected compact turns (<=6), got ${result.size}", result.size <= 6)

        // 0% early-word loss: the very opening words of frame 0 must survive intact in turn 0!
        assertTrue(
            "Opening words lost during sliding stitch: ${result[0].text}",
            result[0].text.startsWith("kalimat1kata1 kalimat1kata2 kalimat1kata3 kalimat1kata4")
        )

        // Verify the final sentence's ending word also made it into the transcript
        val combined = result.joinToString(" ") { it.text }
        assertTrue("Missing early sentence 1 end", combined.contains("kalimat1akhir."))
        assertTrue("Missing middle sentence 4 end", combined.contains("kalimat4akhir."))
        assertTrue("Missing final sentence 7 end", combined.contains("kalimat7akhir."))
    }

    @Test
    fun rapidDistinctSentencesSharingOpeningPrefix_within8sAfterPeriod_producesTwoItems() {
        var nowSec = 10.0
        val engine = TranscriptTurnEngine(clockSec = { nowSec })

        val e1 = engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(ParsedCaption("Budi Santoso", "BS", "Saya setuju dengan usulan itu.")),
            sourceLabel = "Auto Caption",
            timestampStr = "10:00:10",
            wallEpochSec = 10.0
        )
        assertEquals(TurnAction.INSERTED, e1[0].action)

        // 3 seconds later (< 8s SENTENCE_END_CUT_SECONDS), same speaker, same 2-word prefix, distinct sentence
        nowSec = 13.0
        val e2 = engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(ParsedCaption("Budi Santoso", "BS", "Saya setuju untuk jadwal besok.")),
            sourceLabel = "Auto Caption",
            timestampStr = "10:00:13",
            wallEpochSec = 13.0
        )
        assertEquals(TurnAction.INSERTED, e2[0].action)

        val snap = engine.snapshot()
        assertEquals(2, snap.size)
        assertEquals("Saya setuju dengan usulan itu.", snap[0].text)
        assertEquals("Saya setuju untuk jadwal besok.", snap[1].text)
    }

    @Test
    fun prematureAsrPeriodContinuation_mergesUnder8sAndSplitsOver8s() {
        var nowSec = 10.0
        val engine = TranscriptTurnEngine(clockSec = { nowSec })

        engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(ParsedCaption("Fairuz Zahran", "FZ", "Kita mulai rapat.")),
            sourceLabel = "Auto Caption",
            timestampStr = "10:00:10",
            wallEpochSec = 10.0
        )

        // 4.5s later (< 8.0s): ASR removes premature period and appends rest of the sentence -> MUST merge
        nowSec = 14.5
        val eMerge = engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(ParsedCaption("Fairuz Zahran", "FZ", "Kita mulai rapat evaluasi produk hari ini.")),
            sourceLabel = "Auto Caption",
            timestampStr = "10:00:14",
            wallEpochSec = 14.5
        )
        assertEquals(TurnAction.UPDATED, eMerge[0].action)
        assertEquals(1, engine.size())
        assertEquals("Kita mulai rapat evaluasi produk hari ini.", engine.snapshot()[0].text)

        // 9.5s later (> 8.0s cutoff after terminated turn): MUST create a new turn
        nowSec = 24.0
        val eSplit = engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(
                ParsedCaption("Fairuz Zahran", "FZ", "Kita mulai rapat evaluasi produk hari ini bersama tim desain.")
            ),
            sourceLabel = "Auto Caption",
            timestampStr = "10:00:24",
            wallEpochSec = 24.0
        )
        assertEquals(TurnAction.INSERTED, eSplit[0].action)
        assertEquals(2, engine.size())
    }

    @Test
    fun retroactiveEarlyWordAsrCorrection_updatesInPlaceWithoutDuplicating() {
        var nowSec = 10.0
        val engine = TranscriptTurnEngine(clockSec = { nowSec })

        engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(ParsedCaption("Budi Santoso", "BS", "Zoom nya putus putus")),
            sourceLabel = "Auto Caption",
            timestampStr = "10:00:10",
            wallEpochSec = 10.0
        )

        nowSec = 12.0
        val eCorrect = engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(ParsedCaption("Budi Santoso", "BS", "Zoomnya putus putus tadi pas presentasi")),
            sourceLabel = "Auto Caption",
            timestampStr = "10:00:12",
            wallEpochSec = 12.0
        )
        assertEquals(TurnAction.UPDATED, eCorrect[0].action)
        assertEquals(1, engine.size())
        assertEquals("Zoomnya putus putus tadi pas presentasi", engine.snapshot()[0].text)

        // Shorter flicker regression must NOT erase already captured words
        nowSec = 13.0
        val eFlicker = engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(ParsedCaption("Budi Santoso", "BS", "Zoomnya putus putus")),
            sourceLabel = "Live OCR",
            timestampStr = "10:00:13",
            wallEpochSec = 13.0
        )
        assertEquals(TurnAction.IGNORED, eFlicker[0].action)
        assertEquals("Zoomnya putus putus tadi pas presentasi", engine.snapshot()[0].text)
    }

    @Test
    fun multiEngine300FrameConcurrencyRace_enforcesSourcePriorityAndSpeakerEquivalence() {
        var nowSec = 10.0
        val engine = TranscriptTurnEngine(clockSec = { nowSec })

        val turnScripts = listOf(
            Triple(
                "Selamat pagi semuanya kita bahas arsitektur aplikasi",
                "Selamat pagi semuanya kita bahas arsitektur aplikasi versi lima.",
                "Selamat pagi semuanya kita bahas arsitektur ap1ikasi versi 1ima." // noisy OCR
            ),
            Triple(
                "Target performa minggu ini adalah latensi rendah",
                "Target performa minggu ini adalah latensi rendah untuk semua modul.",
                "Target performa minggu ini adalah latensi rcndah untuk semua m0dul."
            ),
            Triple(
                "Keamanan jembatan lokal sudah diverifikasi penuh",
                "Keamanan jembatan lokal sudah diverifikasi penuh terhadap serangan jaringan.",
                "Keamanan jembatan lokal sudah diverifikasi pcnuh terhadap serangan jaringam."
            ),
            Triple(
                "Tim desain telah menyelesaikan ikon baru",
                "Tim desain telah menyelesaikan ikon baru bagi perangkat tablet Huawei.",
                "Tim desain telah menyelesaikan ikon baru bagi pcrangkat tablet Huawci."
            ),
            Triple(
                "Dokumentasi pengguna akan diperbarui besok sore",
                "Dokumentasi pengguna akan diperbarui besok sore sebelum rilis resmi.",
                "Dokumentasi pengguna akan diperbarui besok sore scbelum rilis rcsm1."
            ),
            Triple(
                "Terima kasih banyak atas kerja keras tim",
                "Terima kasih banyak atas kerja keras tim selama sprint bulan ini.",
                "Terima kasih banyak atas kerja keras tim sc1ama sprint bulan ini."
            )
        )

        val speakerVariants = listOf(
            "Fairuz Zahran (Host)",
            "Fairuz Zahran",
            "FZ",
            "Fairuz Zahram"
        )

        var frameCount = 0
        for ((turnIdx, script) in turnScripts.withIndex()) {
            // Advance 12s between completed turns so each script is a clean new turn
            nowSec = 10.0 + turnIdx * 20.0
            val (partial, cleanFinal, noisyOcr) = script

            // 50 interleaved multi-engine frames per turn = 300 total frames
            for (sub in 0 until 50) {
                nowSec += 0.1
                val variant = speakerVariants[(turnIdx + sub) % speakerVariants.size]
                val (source, text) = when {
                    sub == 0 -> "Live OCR" to partial
                    sub == 1 -> "Auto Caption" to cleanFinal
                    sub % 5 == 0 -> "Zoom Web Sync" to cleanFinal
                    sub % 3 == 0 -> "Auto Caption" to cleanFinal
                    else -> "Live OCR" to noisyOcr
                }
                engine.ingest(
                    sessionId = 1L,
                    detectedItems = listOf(ParsedCaption(variant, CaptionParser.getInitials(variant), text)),
                    sourceLabel = source,
                    timestampStr = "10:%02d:%02d".format(turnIdx, sub),
                    wallEpochSec = nowSec
                )
                frameCount++
            }
        }

        assertEquals(300, frameCount)
        val result = engine.snapshot()
        assertEquals("Must produce exactly 6 turns with zero cross-engine duplicates", 6, result.size)

        for ((idx, item) in result.withIndex()) {
            // Clean Accessibility / Web Sync text must NEVER be degraded by noisy OCR typos
            assertEquals("Turn $idx was degraded by OCR noise", turnScripts[idx].second, item.text)
            assertFalse("Turn $idx regressed to initials", item.speaker == "FZ")
            assertFalse("Turn $idx regressed to Pembicara", item.speaker == "Pembicara")
            assertTrue("Turn $idx speaker should match Fairuz Zahran", CaptionParser.areSameSpeaker(item.speaker, "Fairuz Zahran"))
        }
    }

    @Test
    fun pembicaraWildcardGuard_protectsCompletedNamedTurnAndAllowsIncompleteContinuation() {
        var nowSec = 10.0
        val engine = TranscriptTurnEngine(clockSec = { nowSec })

        // 1. Completed named turn (ends with '.')
        engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(ParsedCaption("Fairuz Zahran", "FZ", "Terima kasih atas perhatiannya.")),
            sourceLabel = "Auto Caption",
            timestampStr = "10:00:10",
            wallEpochSec = 10.0
        )

        // 2s later (<8s), unnamed "Pembicara" emits text sharing prefix -> MUST NOT merge into completed named turn
        nowSec = 12.0
        val blockedEvent = engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(
                ParsedCaption("Pembicara", "P", "Terima kasih atas perhatiannya, giliran saya presentasi.")
            ),
            sourceLabel = "Live OCR",
            timestampStr = "10:00:12",
            wallEpochSec = 12.0
        )
        assertEquals(TurnAction.INSERTED, blockedEvent[0].action)
        assertEquals(2, engine.size())
        assertEquals("Fairuz Zahran", engine.snapshot()[0].speaker)
        assertEquals("Terima kasih atas perhatiannya.", engine.snapshot()[0].text)
        assertEquals("Pembicara", engine.snapshot()[1].speaker)

        // 2. Contrast: Incomplete named turn (no terminal punctuation) SHOULD allow "Pembicara" continuation
        nowSec = 40.0
        engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(ParsedCaption("Budi Santoso", "BS", "Sekarang kita masuk ke bagian")),
            sourceLabel = "Auto Caption",
            timestampStr = "10:00:40",
            wallEpochSec = 40.0
        )
        nowSec = 42.0
        val allowedEvent = engine.ingest(
            sessionId = 1L,
            detectedItems = listOf(
                ParsedCaption("Pembicara", "P", "Sekarang kita masuk ke bagian demonstrasi langsung.")
            ),
            sourceLabel = "Live OCR",
            timestampStr = "10:00:42",
            wallEpochSec = 42.0
        )
        assertEquals(TurnAction.UPDATED, allowedEvent[0].action)
        assertEquals(3, engine.size())
        assertEquals("Budi Santoso", engine.snapshot()[2].speaker)
        assertEquals("Sekarang kita masuk ke bagian demonstrasi langsung.", engine.snapshot()[2].text)
    }

    @Test
    fun throughputStressBenchmark_2500LongCaptionUpdatesCompletesWithinBudget() {
        val speakers = arrayOf("Fairuz Zahran", "Dr. Budi Santoso", "Siti Rahma", "Ahmad Fauzi")
        val turnBodies = Array(100) { g ->
            (1..28).joinToString(" ") { idx -> "topik${g}kata${idx}" }
        }

        // Brief warmup on a scratch engine to avoid cold-JVM regex compilation skewing benchmark timing
        val warmup = TranscriptTurnEngine(clockSec = { 1.0 })
        repeat(20) { w ->
            warmup.ingest(
                sessionId = 1L,
                detectedItems = listOf(ParsedCaption("Warmup User", "WU", "Pemanasan mesin transkrip langkah $w.")),
                sourceLabel = "Auto Caption",
                timestampStr = "09:59:59",
                wallEpochSec = 1.0
            )
        }

        var nowSec = 0.0
        val engine = TranscriptTurnEngine(clockSec = { nowSec })

        val startNanos = System.nanoTime()
        for (i in 0 until 2500) {
            nowSec = i * 0.25
            val turnGroup = i / 25
            val stepInGroup = i % 25
            val speaker = speakers[turnGroup % speakers.size]
            val body = turnBodies[turnGroup]
            val prefix = body.take(minOf(body.length, 220 + (stepInGroup * 3)))
            val text = if (stepInGroup == 24) "$prefix selesai." else "$prefix tahap$stepInGroup"
            // Interleave Auto Caption & Live OCR; ensure final punctuated frame arrives from Auto Caption
            val source = if (stepInGroup == 24 || stepInGroup % 2 == 0) "Auto Caption" else "Live OCR"

            engine.ingest(
                sessionId = 1L,
                detectedItems = listOf(ParsedCaption(speaker, CaptionParser.getInitials(speaker), text)),
                sourceLabel = source,
                timestampStr = "10:00:00",
                wallEpochSec = nowSec
            )
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        assertTrue("2,500 caption updates took ${elapsedMs}ms (budget: <5000ms)", elapsedMs < 5000L)
        assertTrue("Expected ~100 consolidated turns, got ${engine.size()}", engine.size() in 80..120)
    }
}
