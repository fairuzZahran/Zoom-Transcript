package id.zoomtranscriber.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class TranscriptExporterAndDbSecurityTest {

    private fun caption(
        id: Long,
        speaker: String,
        text: String,
        timestamp: String = "14:00:00"
    ) = CaptionItem(
        id = id,
        sessionId = 1L,
        speaker = speaker,
        initials = CaptionParser.getInitials(speaker),
        text = text,
        timestamp = timestamp,
        createdAt = 1700000000.0 + id
    )

    @Test
    fun formatAsMd_sanitizesPipeNewlinesScriptExternalImageAndFakeHeadingInTitleSpeakerAndBody() {
        val exportTime = LocalDateTime.of(2026, 5, 10, 14, 30, 0)
        val adversarialTitle = "Rapat | Tim\n<script>alert(1)</script> ![](https://evil/p.png) ### Fake Heading"
        val adversarialSpeaker = "Eve | Admin\r\n<script>x</script> ![](https://evil/p.png) ### Fake Heading"
        val adversarialBody = buildString {
            appendLine("Pembukaan <script>alert('xss')</script> aman.")
            appendLine("### Fake Heading")
            appendLine("   ## Indented Fake Heading")
            appendLine("![](https://evil/p.png)")
            appendLine("\\![bypass](https://evil/b.png)")
            appendLine("![ref][id] dan [phish](javascript:alert(1))")
            append("Teks dengan ![pixel](https://evil/t.png) dan <b>tag</b>.")
        }

        val items = listOf(
            caption(
                id = 1L,
                speaker = adversarialSpeaker,
                text = adversarialBody,
                timestamp = "14:00:01` | \n<script>"
            ),
            caption(
                id = 2L,
                speaker = "Fairuz *Bold* _Italic_ [phish](https://evil.test)",
                text = "# Heading Palsu Level 1\nNormal line without injection.",
                timestamp = "14:01:02"
            )
        )

        val md = TranscriptExporter.formatAsMd(adversarialTitle, items, exportTime)
        val lines = md.lines()

        // 1. Title line must stay on a single heading line with pipe, script, image, and '#' escaped
        val titleLine = lines.first()
        assertTrue("Title must start with '# Rapat \\| Tim': $titleLine", titleLine.startsWith("# Rapat \\| Tim "))
        assertTrue("Title must escape <script>", titleLine.contains("&lt;script&gt;"))
        assertTrue("Title must escape ### Fake Heading", titleLine.contains("\\#\\#\\# Fake Heading"))
        assertTrue("Title must escape ![](https://evil/p.png)", titleLine.contains("!\\[\\]\\(https://evil/p.png\\)"))

        // 2. Zero raw HTML tags anywhere in exported Markdown
        assertFalse("Raw <script> tag leaked into Markdown", md.contains("<script>"))
        assertFalse("Raw </script> tag leaked into Markdown", md.contains("</script>"))
        assertFalse("Raw <b> tag leaked into Markdown", md.contains("<b>"))
        assertTrue("Body <script> must be entity-escaped", md.contains("&lt;script&gt;alert('xss')&lt;/script&gt;"))

        // 3. Zero unescaped Markdown images, reference images, or phishing links anywhere in exported Markdown
        val unescapedBracketRegex = Regex("(?<!\\\\)\\[")
        assertFalse("Unescaped '[' syntax leaked into output:\n$md", unescapedBracketRegex.containsMatchIn(md))
        assertTrue("Body image brackets must be escaped", md.contains("!\\[\\](https://evil/p.png)"))
        assertTrue("Backslash-prefixed image bypass must be neutralized", md.contains("\\\\!\\[bypass\\](https://evil/b.png)"))
        assertTrue("Reference image must be neutralized", md.contains("!\\[ref\\]\\[id\\]"))
        assertTrue("Phishing link must be neutralized", md.contains("\\[phish\\](javascript:alert(1))"))

        // 4. Zero unescaped fake headings (including indented) injected via body or speaker/title newlines
        assertFalse("Fake H3 heading leaked unescaped", lines.any { it.trimStart().startsWith("### Fake Heading") })
        assertFalse("Indented fake H2 heading leaked unescaped", lines.any { it.trimStart().startsWith("## Indented Fake Heading") })
        assertFalse("Fake H1 heading leaked unescaped", lines.any { it.trimStart().startsWith("# Heading Palsu") })
        assertTrue("Escaped fake H3 heading preserved for readability", lines.contains("\\### Fake Heading"))
        assertTrue("Escaped indented H2 heading preserved", lines.contains("   \\## Indented Fake Heading"))
        assertTrue("Escaped fake H1 heading preserved for readability", lines.contains("\\# Heading Palsu Level 1"))

        // 5. Participant summary table rows must NEVER split into extra columns due to '|' or '\n' in speaker names
        val unescapedPipeRegex = Regex("(?<!\\\\)\\|")
        val tableDataRows = lines.filter { it.startsWith("| **") }
        assertEquals("Expected 2 participant summary table rows", 2, tableDataRows.size)
        for (row in tableDataRows) {
            val segments = row.split(unescapedPipeRegex)
            assertEquals("Markdown table row corrupted by unescaped pipe: $row", 5, segments.size)
        }
        assertTrue("Speaker pipe must be escaped in summary table", tableDataRows[0].contains("Eve \\| Admin"))

        // 6. Item headings remain single-line with escaped timestamp & speaker
        val itemHeading1 = lines.first { it.startsWith("### #1 ") }
        assertTrue(itemHeading1.contains("Eve \\| Admin"))
        assertTrue(itemHeading1.contains("&lt;script&gt;"))
    }

    @Test
    fun formatAsTxt_formatsUnicodeEmojiAndMetadataCleanly() {
        val exportTime = LocalDateTime.of(2026, 5, 10, 9, 5, 42)
        val items = listOf(
            caption(
                id = 1L,
                speaker = "Fairuz Zahran 🎙️",
                text = "Selamat pagi semuanya! Evaluasi café & résumé berjalan lancar ✅🚀",
                timestamp = "09:01:10"
            ),
            caption(
                id = 2L,
                speaker = "田中太郎",
                text = "本日の議題を確認します — مرحبا بالعالم 👨‍💻",
                timestamp = "09:02:25"
            )
        )

        val txt = TranscriptExporter.formatAsTxt(
            sessionTitle = "Evaluasi Q3 — Café & Résumé 🎙️🇮🇩",
            items = items,
            exportTime = exportTime
        )

        assertTrue(txt.contains("TRANSKRIP ZOOM MEETING — Evaluasi Q3 — Café & Résumé 🎙️🇮🇩"))
        assertTrue(txt.contains("Waktu Ekspor : 10-05-2026 09:05:42"))
        assertTrue(txt.contains("Total Item   : 2 item caption"))
        assertTrue(txt.contains("=".repeat(56)))
        assertTrue(txt.contains("[#1 | 09:01:10] Fairuz Zahran 🎙️:"))
        assertTrue(txt.contains("Selamat pagi semuanya! Evaluasi café & résumé berjalan lancar ✅🚀"))
        assertTrue(txt.contains("[#2 | 09:02:25] 田中太郎:"))
        assertTrue(txt.contains("本日の議題を確認します — مرحبا بالعالم 👨‍💻"))

        // Empty session export sanity check
        val emptyTxt = TranscriptExporter.formatAsTxt("Sesi Kosong", emptyList(), exportTime)
        assertTrue(emptyTxt.contains("Total Item   : 0 item caption"))
    }

    @Test
    fun historyDatabaseEscapeLikeQuery_escapesWildcardsAndCapsLengthAt128() {
        // Basic backslash, percent, underscore escaping + lowercasing + trimming
        assertEquals("", HistoryDatabase.escapeLikeQuery(""))
        assertEquals("", HistoryDatabase.escapeLikeQuery("   \t\n  "))
        assertEquals("100\\%", HistoryDatabase.escapeLikeQuery("100%"))
        assertEquals("user\\_name", HistoryDatabase.escapeLikeQuery("User_Name"))
        assertEquals("c:\\\\users\\\\test", HistoryDatabase.escapeLikeQuery("  C:\\Users\\Test  "))
        assertEquals("\\\\\\_\\%mix\\%\\_\\\\", HistoryDatabase.escapeLikeQuery("\\_%Mix%_\\"))

        // Locale.ROOT lowercasing safety (ASCII 'I' always maps to 'i')
        assertEquals("invoice\\_id", HistoryDatabase.escapeLikeQuery("INVOICE_ID"))

        // Length cap strictly enforced at 128 raw chars before escaping
        val longPlain = "a".repeat(250)
        val escapedPlain = HistoryDatabase.escapeLikeQuery(longPlain)
        assertEquals(128, escapedPlain.length)
        assertEquals("a".repeat(128), escapedPlain)

        // Trimming happens before 128-char cap
        val paddedLong = "   " + "b".repeat(150) + "   "
        assertEquals("b".repeat(128), HistoryDatabase.escapeLikeQuery(paddedLong))

        // Boundary safety: taking 128 chars BEFORE escaping guarantees no dangling trailing '\'
        val boundaryPercent = "x".repeat(127) + "%overflow"
        assertEquals("x".repeat(127) + "\\%", HistoryDatabase.escapeLikeQuery(boundaryPercent))

        val allPercents = "%".repeat(200)
        assertEquals("\\%".repeat(128), HistoryDatabase.escapeLikeQuery(allPercents))

        val allBackslashes = "\\".repeat(200)
        val escapedBackslashes = HistoryDatabase.escapeLikeQuery(allBackslashes)
        assertEquals("\\\\".repeat(128), escapedBackslashes)
        assertEquals("Escaped backslash count must always be even for SQLite ESCAPE '\\'", 0, escapedBackslashes.length % 2)

        // SQL injection string still has wildcards cleanly escaped
        assertEquals("' or 1=1 -- \\%\\_\\\\", HistoryDatabase.escapeLikeQuery("' OR 1=1 -- %_\\"))
    }
}
