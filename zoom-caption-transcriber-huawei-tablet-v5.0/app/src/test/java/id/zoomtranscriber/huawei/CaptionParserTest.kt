package id.zoomtranscriber.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionParserTest {

    @Test
    fun getInitials_handlesEmptyShortMultiWordAndEmojiNames() {
        assertEquals("P", CaptionParser.getInitials(null))
        assertEquals("P", CaptionParser.getInitials("   "))
        assertEquals("LR", CaptionParser.getInitials("lr"))
        assertEquals("FZ", CaptionParser.getInitials("Fairuz Zahran"))
        assertEquals("BU", CaptionParser.getInitials("Budi"))
        // Pastikan emoji (UTF-16 surrogate pair) tidak menghasilkan unpaired surrogate
        assertEquals("FA", CaptionParser.getInitials("Fairuz 🎙️"))
        assertEquals("P", CaptionParser.getInitials("🎙️🔥"))
    }

    @Test
    fun cleanOcrLineText_preservesUnicodeAndRemovesEdgeNoise() {
        assertEquals("Halo dunia!", CaptionParser.cleanOcrLineText("  • | Halo   dunia! ~ "))
        assertEquals("Café déjà vu", CaptionParser.cleanOcrLineText("— Café   déjà vu —"))
        assertEquals("", CaptionParser.cleanOcrLineText("   ---   "))
    }

    @Test
    fun isSameEvolvingUtterance_mergesLiveGrowthAndSlidingWindow() {
        assertTrue(
            CaptionParser.isSameEvolvingUtterance(
                "Selamat pagi semuanya",
                "Selamat pagi semuanya kita mulai rapat hari ini"
            )
        )
        assertTrue(
            CaptionParser.isSameEvolvingUtterance(
                "Kita akan membahas target kuartal ketiga tahun ini bersama tim",
                "kuartal ketiga tahun ini bersama tim produk dan engineering"
            )
        )
        assertFalse(
            CaptionParser.isSameEvolvingUtterance(
                "Saya mau menjelaskan laporan keuangan bulan Januari kemarin secara rinci",
                "Saya mau bertanya jadwal rilis aplikasi versi berikutnya kapan ya"
            )
        )
    }

    @Test
    fun parseOcrLinesToItems_separatesSpeakerHeaderAndColonPatternWithoutSplittingTimestamps() {
        val lines = listOf(
            OcrLine(y = 10, h = 24, text = "Fairuz Zahran"),
            OcrLine(y = 38, h = 26, text = "Catatan: rapat mulai pukul 10:30 WIB ya."),
            OcrLine(y = 110, h = 26, text = "Budi Santoso: Ya terdengar jelas sekali."),
            OcrLine(y = 180, h = 26, text = "10:30 meeting starts right now.")
        )

        val parsed = CaptionParser.parseOcrLinesToItems(lines)
        assertEquals(3, parsed.size)

        // Header pembicara tidak tertimpa oleh tanda ':' di dalam kalimat
        assertEquals("Fairuz Zahran", parsed[0].speaker)
        assertEquals("FZ", parsed[0].initials)
        assertEquals("Catatan: rapat mulai pukul 10:30 WIB ya.", parsed[0].text)

        assertEquals("Budi Santoso", parsed[1].speaker)
        assertEquals("BS", parsed[1].initials)
        assertEquals("Ya terdengar jelas sekali.", parsed[1].text)

        // Timestamp "10:30" tidak dianggap nama pembicara "10"
        assertEquals("Pembicara", parsed[2].speaker)
        assertEquals("10:30 meeting starts right now.", parsed[2].text)
    }

    @Test
    fun parseOcrLinesToItems_extractsTwoLetterInitialBadgeAndSkipsCommonWords() {
        val lines = listOf(
            OcrLine(y = 10, h = 24, text = "LR Selamat datang di sesi demo."),
            OcrLine(y = 80, h = 24, text = "DI pertemuan ini kita bahas roadmap.")
        )

        val parsed = CaptionParser.parseOcrLinesToItems(lines)
        assertEquals(2, parsed.size)

        assertEquals("LR", parsed[0].speaker)
        assertEquals("Selamat datang di sesi demo.", parsed[0].text)

        assertEquals("Pembicara", parsed[1].speaker)
        assertEquals("DI pertemuan ini kita bahas roadmap.", parsed[1].text)
    }

    @Test
    fun rejectsSelfEchoAndGarbledOcrArtifactsPreservesRealSpeech() {
        val junkSamples = listOf(
            "PemUIcara ZIO TPE Penlcara PreLDLaLa I",
            "PempiCara lziOL PE",
            "PempIcara i2:|| |L PE relulLala",
            "rieLULALA I",
            "Pembicara 12:11 1 PE Pembicara 12:11 PE",
            "Pembicara PE Pembicara PE Pembicara 12:11 LPE Per",
            "I2|P PempIcara I2:|| |L PE Pemolcar",
            "O0 O0",
            "Siap Mencatat Rapat Zoom",
            "Aktifkan Auto-Caption"
        )
        for (sample in junkSamples) {
            val parsed = CaptionParser.parseOcrLinesToItems(listOf(OcrLine(y = 10, h = 24, text = sample)))
            assertTrue("Expected OCR noise rejected: $sample", parsed.isEmpty())
        }

        val validSamples = listOf(
            "Halo semuanya selamat pagi",
            "Halo",
            "Kita pakai YouTube dan WhatsApp di iOS 26 hari ini.",
            "Target Q4 2026 naik 25% untuk API REST dan TWS.",
            "Dr. Budi Santoso: Terima kasih atas presentasinya."
        )
        for (sample in validSamples) {
            val parsed = CaptionParser.parseOcrLinesToItems(listOf(OcrLine(y = 10, h = 24, text = sample)))
            assertEquals("Expected valid caption preserved: $sample", 1, parsed.size)
        }
    }
}
