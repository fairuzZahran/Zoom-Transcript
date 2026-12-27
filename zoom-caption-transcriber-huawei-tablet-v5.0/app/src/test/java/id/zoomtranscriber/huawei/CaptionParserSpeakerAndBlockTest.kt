package id.zoomtranscriber.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionParserSpeakerAndBlockTest {

    @Test
    fun indonesianAndEnglishTitlesDegreesAndZoomTags_parsedCleanlyWithInitials() {
        val cases = listOf(
            "Dr. Budi Santoso: Kita mulai sesi pagi ini." to Triple("Dr. Budi Santoso", "BS", "Kita mulai sesi pagi ini."),
            "Prof. Dr. Ir. Ahmad Fauzi: Terima kasih atas undangannya." to Triple("Prof. Dr. Ir. Ahmad Fauzi", "AF", "Terima kasih atas undangannya."),
            "Budi Santoso, S.Kom.: Laporan modul sudah siap." to Triple("Budi Santoso, S.Kom.", "BS", "Laporan modul sudah siap."),
            "Fairuz Zahran (Host): Silakan bagikan layar presentasi." to Triple("Fairuz Zahran (Host)", "FZ", "Silakan bagikan layar presentasi."),
            "Budi (You): Suara saya sudah masuk ya." to Triple("Budi (You)", "BU", "Suara saya sudah masuk ya."),
            "Budi (Host, me): Baik kita lanjut ke agenda dua." to Triple("Budi (Host, me)", "BU", "Baik kita lanjut ke agenda dua."),
            "Siti Rahma, Ph.D.: Hasil eksperimen sangat konsisten." to Triple("Siti Rahma, Ph.D.", "SR", "Hasil eksperimen sangat konsisten."),
            "Ahmad bin Abdullah: Semua tim sudah hadir lengkap." to Triple("Ahmad bin Abdullah", "AB", "Semua tim sudah hadir lengkap.")
        )

        for ((rawLine, expected) in cases) {
            val parsed = CaptionParser.parseOcrLinesToItems(listOf(OcrLine(y = 10, h = 26, text = rawLine)))
            assertEquals("Expected 1 item for [$rawLine]", 1, parsed.size)
            assertEquals("Speaker mismatch for [$rawLine]", expected.first, parsed[0].speaker)
            assertEquals("Initials mismatch for [$rawLine]", expected.second, parsed[0].initials)
            assertEquals("Body mismatch for [$rawLine]", expected.third, parsed[0].text)
        }

        // Also verify standalone header lines (smaller header above body)
        val headerParsed = CaptionParser.parseOcrLinesToItems(
            listOf(
                OcrLine(y = 10, h = 20, text = "Prof. Dr. Ir. Ahmad Fauzi"),
                OcrLine(y = 34, h = 26, text = "Agenda utama hari ini adalah evaluasi sistem."),
                OcrLine(y = 120, h = 20, text = "Budi Santoso, S.Kom."),
                OcrLine(y = 144, h = 26, text = "Semua pengujian berjalan tanpa kendala."),
                OcrLine(y = 230, h = 20, text = "Budi (Host, me)"),
                OcrLine(y = 254, h = 26, text = "Silakan kirim catatan rapat ke grup.")
            )
        )
        assertEquals(3, headerParsed.size)
        assertEquals("Prof. Dr. Ir. Ahmad Fauzi", headerParsed[0].speaker)
        assertEquals("AF", headerParsed[0].initials)
        assertEquals("Budi Santoso, S.Kom.", headerParsed[1].speaker)
        assertEquals("BS", headerParsed[1].initials)
        assertEquals("Budi (Host, me)", headerParsed[2].speaker)
        assertEquals("BU", headerParsed[2].initials)
    }

    @Test
    fun speakerMatching_areSameSpeakerAndPickBetterSpeakerName() {
        // Role tags & honorifics
        assertEquals("Fairuz Zahran", CaptionParser.stripZoomRoleTags("Fairuz Zahran (Host)"))
        assertEquals("Budi", CaptionParser.stripZoomRoleTags("Budi (You)"))
        assertEquals("Budi", CaptionParser.stripZoomRoleTags("Budi (Host, me)"))
        assertEquals("Siti Rahma", CaptionParser.stripZoomRoleTags("Siti Rahma (Co-Host)"))

        // Same speaker across Zoom Web, Accessibility, and OCR variants
        assertTrue(CaptionParser.areSameSpeaker("Fairuz Zahran (Host)", "Fairuz Zahran"))
        assertTrue(CaptionParser.areSameSpeaker("Fairuz Zahran", "FZ"))
        assertTrue(CaptionParser.areSameSpeaker("FZ", "Fairuz Zahran (Host)"))
        assertTrue(CaptionParser.areSameSpeaker("Fairuz Zahran", "Fairuz Zahram"))
        assertTrue(CaptionParser.areSameSpeaker("Dr. Budi Santoso", "Budi Santoso"))
        assertTrue(CaptionParser.areSameSpeaker("Prof. Dr. Ir. Ahmad Fauzi", "Ahmad Fauzi"))
        assertTrue(CaptionParser.areSameSpeaker("Budi (You)", "Budi (Host, me)"))

        // Distinct speakers must NOT match
        assertFalse(CaptionParser.areSameSpeaker("Fairuz Zahran", "Budi Santoso"))
        assertFalse(CaptionParser.areSameSpeaker("Budi", "Siti"))
        assertFalse(CaptionParser.areSameSpeaker("FZ", "Budi Santoso"))
        assertFalse(CaptionParser.areSameSpeaker("", "Fairuz Zahran"))

        // pickBetterSpeakerName prefers full names over generic "Pembicara" and 2-letter initials
        assertEquals("Fairuz Zahran", CaptionParser.pickBetterSpeakerName("Pembicara", "Fairuz Zahran"))
        assertEquals("Fairuz Zahran", CaptionParser.pickBetterSpeakerName("Fairuz Zahran", "Pembicara"))
        assertEquals("Fairuz Zahran", CaptionParser.pickBetterSpeakerName("FZ", "Fairuz Zahran"))
        assertEquals("Fairuz Zahran", CaptionParser.pickBetterSpeakerName("Fairuz Zahran", "FZ"))
        assertEquals("Fairuz Zahran", CaptionParser.pickBetterSpeakerName("Fairuz", "Fairuz Zahran"))
        assertEquals("Fairuz Zahran", CaptionParser.pickBetterSpeakerName("Fairuz Zahran", "Fairuz Zahran (Host)"))
    }

    @Test
    fun colonFalsePositives_timestampsRatiosUrlsAndDiscourseMarkersNeverSplit() {
        val falsePositiveSentences = listOf(
            "Pukul 10:30 kita mulai",
            "Meeting at 2:30 PM",
            "Rasio 16:9",
            "Buka https://zoom.us/j/123",
            "Catatan: rapat jam 2",
            "Note: please mute",
            "Agenda hari ini: evaluasi Q3",
            "Pukul 10: 30 kita mulai rapat",
            "Summary: semua target kuartal tercapai",
            "Langkah 1: buka pengaturan aplikasi",
            "Info: link dokumen sudah dibagikan"
        )

        for (sentence in falsePositiveSentences) {
            val parsed = CaptionParser.parseOcrLinesToItems(listOf(OcrLine(y = 10, h = 26, text = sentence)))
            assertEquals("Expected 1 item for [$sentence]", 1, parsed.size)
            assertEquals("False speaker extracted for [$sentence]", "Pembicara", parsed[0].speaker)
            assertEquals("Text altered for [$sentence]", sentence, parsed[0].text)
        }
    }

    @Test
    fun wrappedTwoLineCaptionWithoutSpeakerHeader_doesNotHijackLineZeroAsSpeaker() {
        val indonesianOpenerWrapped = listOf(
            OcrLine(y = 10, h = 26, text = "Kita akan melanjutkan pembahasan"),
            OcrLine(y = 40, h = 26, text = "terkait target kuartal ketiga tahun ini.")
        )
        val parsedId = CaptionParser.parseOcrLinesToItems(indonesianOpenerWrapped)
        assertEquals(1, parsedId.size)
        assertEquals("Pembicara", parsedId[0].speaker)
        assertEquals(
            "Kita akan melanjutkan pembahasan terkait target kuartal ketiga tahun ini.",
            parsedId[0].text
        )

        val nonStopwordSentenceWrapped = listOf(
            OcrLine(y = 10, h = 26, text = "Materi evaluasi kinerja tim produk"),
            OcrLine(y = 40, h = 26, text = "akan dibagikan setelah rapat selesai.")
        )
        val parsedNonStop = CaptionParser.parseOcrLinesToItems(nonStopwordSentenceWrapped)
        assertEquals(1, parsedNonStop.size)
        assertEquals("Pembicara", parsedNonStop[0].speaker)
        assertEquals(
            "Materi evaluasi kinerja tim produk akan dibagikan setelah rapat selesai.",
            parsedNonStop[0].text
        )

        val englishWrapped = listOf(
            OcrLine(y = 10, h = 26, text = "The deployment pipeline finished running"),
            OcrLine(y = 40, h = 26, text = "with zero regressions across all test suites.")
        )
        val parsedEn = CaptionParser.parseOcrLinesToItems(englishWrapped)
        assertEquals(1, parsedEn.size)
        assertEquals("Pembicara", parsedEn[0].speaker)
        assertEquals(
            "The deployment pipeline finished running with zero regressions across all test suites.",
            parsedEn[0].text
        )
    }

    @Test
    fun twoLetterAcronyms_preservedWithoutFalseSplitting() {
        val acronymCaptions = listOf(
            "PT Maju Bersama mengumumkan rilis baru.",
            "WA Grup tim sudah aktif sejak pagi.",
            "AI Model terbaru bekerja sangat efisien.",
            "UI Desain tampilan layar kini lebih bersih.",
            "UX Riset menunjukkan kepuasan pengguna naik.",
            "HI Semua selamat datang di sesi demo."
        )

        for (caption in acronymCaptions) {
            val parsed = CaptionParser.parseOcrLinesToItems(listOf(OcrLine(y = 10, h = 26, text = caption)))
            assertEquals("Expected 1 item for [$caption]", 1, parsed.size)
            assertEquals("Acronym hijacked as speaker for [$caption]", "Pembicara", parsed[0].speaker)
            assertEquals("Acronym stripped from text for [$caption]", caption, parsed[0].text)
        }

        // Acronym starting a wrapped second line must also NOT force a block split
        val wrappedWithAcronym = listOf(
            OcrLine(y = 10, h = 26, text = "Kita akan mengintegrasikan teknologi"),
            OcrLine(y = 40, h = 26, text = "AI Modern untuk mempercepat analisis.")
        )
        val parsedWrapped = CaptionParser.parseOcrLinesToItems(wrappedWithAcronym)
        assertEquals(1, parsedWrapped.size)
        assertEquals("Pembicara", parsedWrapped[0].speaker)
        assertEquals("Kita akan mengintegrasikan teknologi AI Modern untuk mempercepat analisis.", parsedWrapped[0].text)

        // Contrast: genuine 2-letter avatar initials badge SHOULD be extracted
        val genuineBadge = CaptionParser.parseOcrLinesToItems(
            listOf(OcrLine(y = 10, h = 26, text = "FZ Selamat pagi semuanya."))
        )
        assertEquals(1, genuineBadge.size)
        assertEquals("FZ", genuineBadge[0].speaker)
        assertEquals("Selamat pagi semuanya.", genuineBadge[0].text)
    }

    @Test
    fun horizontalRowReconstruction_reordersOutOfOrderRightToLeftFragments() {
        val scrambledLines = listOf(
            // Row 1 (y ~ 100): fragments intentionally given right-to-left with ±2px jitter
            OcrLine(y = 102, h = 26, x = 440, text = "jam sepuluh."),
            OcrLine(y = 100, h = 26, x = 20, text = "Fairuz Zahran:"),
            OcrLine(y = 101, h = 26, x = 230, text = "Kita mulai rapat"),
            // Row 2 (y ~ 132): continuation line also right-to-left
            OcrLine(y = 133, h = 26, x = 310, text = "terima kasih."),
            OcrLine(y = 131, h = 26, x = 20, text = "Mohon semua hadir tepat waktu,")
        )

        val parsed = CaptionParser.parseOcrLinesToItems(scrambledLines)
        assertEquals(1, parsed.size)
        assertEquals("Fairuz Zahran", parsed[0].speaker)
        assertEquals("FZ", parsed[0].initials)
        assertEquals(
            "Kita mulai rapat jam sepuluh. Mohon semua hadir tepat waktu, terima kasih.",
            parsed[0].text
        )
    }

    @Test
    fun multiSpeakerStackedBlocks_andSpecialPunctuationEllipsisPreserved() {
        val stacked = listOf(
            OcrLine(y = 10, h = 20, x = 16, text = "Fairuz Zahran (Host)"),
            OcrLine(y = 34, h = 26, x = 16, text = "Biaya lisensi adalah $100 untuk paket [demo]…"),
            OcrLine(y = 110, h = 26, x = 16, text = "Dr. Budi Santoso: Setuju, efisiensi naik 45% (terverifikasi)!"),
            OcrLine(y = 186, h = 26, x = 16, text = "LR Baik, kita catat @tim untuk tindak lanjut…")
        )

        val parsed = CaptionParser.parseOcrLinesToItems(stacked)
        assertEquals(3, parsed.size)

        assertEquals("Fairuz Zahran (Host)", parsed[0].speaker)
        assertEquals("FZ", parsed[0].initials)
        assertEquals("Biaya lisensi adalah $100 untuk paket [demo]…", parsed[0].text)

        assertEquals("Dr. Budi Santoso", parsed[1].speaker)
        assertEquals("BS", parsed[1].initials)
        assertEquals("Setuju, efisiensi naik 45% (terverifikasi)!", parsed[1].text)

        assertEquals("LR", parsed[2].speaker)
        assertEquals("LR", parsed[2].initials)
        assertEquals("Baik, kita catat @tim untuk tindak lanjut…", parsed[2].text)

        // Direct punctuation & noise edge checks
        assertEquals("$100 [demo]…", CaptionParser.cleanOcrLineText("  • $100 [demo]… ~ "))
        assertTrue(CaptionParser.isSelfUiNoise("Zoom Caption Transcriber Live"))
        assertFalse(CaptionParser.isSelfUiNoise("Pembahasan anggaran $100 [demo]…"))
    }
}
