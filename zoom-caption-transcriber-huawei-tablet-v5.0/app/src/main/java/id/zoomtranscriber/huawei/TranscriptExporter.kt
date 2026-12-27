package id.zoomtranscriber.huawei

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Formatter ekspor transkrip murni JVM (`.TXT` dan `.MD` tersanitasi terhadap injeksi Markdown/HTML/gambar eksternal).
 */
object TranscriptExporter {

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val HEADING_OR_SETEXT_LINE_REGEX = Regex("(?m)^([ \\t]{0,3})(#{1,6}\\s|={2,}\\s*$|-{2,}\\s*$)")

    /**
     * Sanitasi teks inline (judul, nama pembicara, sel tabel Markdown) agar tidak memecah tabel
     * atau menyisipkan heading palsu, HTML mentah, maupun tautan phishing.
     */
    fun escapeMarkdownInline(raw: String): String {
        return raw
            .replace("\r", " ")
            .replace("\n", " ")
            .replace("\\", "\\\\")
            .replace("|", "\\|")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("[", "\\[")
            .replace("]", "\\]")
            .replace("(", "\\(")
            .replace(")", "\\)")
            .replace("*", "\\*")
            .replace("_", "\\_")
            .replace("`", "\\`")
            .replace("#", "\\#")
            .trim()
    }

    /**
     * Sanitasi isi paragraf Markdown agar HTML mentah, heading ATX/Setext palsu, tautan phishing,
     * serta seluruh varian gambar eksternal (`![](...)`, `\![](...)`, `![a][id]`, `![a [b]](...)`)
     * dinetralkan sepenuhnya.
     */
    fun escapeMarkdownBody(raw: String): String {
        return raw
            .replace("\\", "\\\\")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("[", "\\[")
            .replace("]", "\\]")
            .replace(HEADING_OR_SETEXT_LINE_REGEX, "$1\\\\$2")
    }

    fun formatAsTxt(
        sessionTitle: String,
        items: List<CaptionItem>,
        exportTime: LocalDateTime = LocalDateTime.now()
    ): String {
        val fmt = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss", Locale.ROOT)
        val sb = StringBuilder(items.size * 96 + 256)
        sb.appendLine("TRANSKRIP ZOOM MEETING — $sessionTitle")
        sb.appendLine("Waktu Ekspor : ${exportTime.format(fmt)}")
        sb.appendLine("Total Item   : ${items.size} item caption")
        sb.appendLine("=".repeat(56))
        sb.appendLine()
        items.forEachIndexed { idx, item ->
            sb.appendLine("[#${idx + 1} | ${item.timestamp}] ${item.speaker}:")
            sb.appendLine(item.text)
            sb.appendLine()
        }
        return sb.toString()
    }

    fun formatAsMd(
        sessionTitle: String,
        items: List<CaptionItem>,
        exportTime: LocalDateTime = LocalDateTime.now()
    ): String {
        val fmt = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm:ss", Locale.ROOT)
        val sb = StringBuilder(items.size * 120 + 384)
        sb.appendLine("# ${escapeMarkdownInline(sessionTitle)}")
        sb.appendLine()
        sb.appendLine("> **Waktu Ekspor:** ${exportTime.format(fmt)}  ")
        sb.appendLine("> **Total Item Caption:** ${items.size} item")
        sb.appendLine()

        val stats = linkedMapOf<String, Pair<Int, Int>>()
        for (item in items) {
            val cur = stats[item.speaker] ?: (0 to 0)
            val wCount = if (item.text.isBlank()) 0 else item.text.trim().split(WHITESPACE_REGEX).size
            stats[item.speaker] = (cur.first + 1) to (cur.second + wCount)
        }

        if (stats.isNotEmpty()) {
            sb.appendLine("## Ringkasan Partisipan")
            sb.appendLine()
            sb.appendLine("| Pembicara | Jumlah Item Caption | Total Kata |")
            sb.appendLine("| :--- | :--- | :--- |")
            for ((spk, st) in stats) {
                sb.appendLine("| **${escapeMarkdownInline(spk)}** | ${st.first} item | ${st.second} kata |")
            }
            sb.appendLine()
            sb.appendLine("---")
            sb.appendLine()
        }

        sb.appendLine("## Daftar Item Caption")
        sb.appendLine()
        items.forEachIndexed { idx, item ->
            val safeTs = escapeMarkdownInline(item.timestamp)
            val safeSpk = escapeMarkdownInline(item.speaker)
            sb.appendLine("### #${idx + 1} · `$safeTs` — **$safeSpk**")
            sb.appendLine(escapeMarkdownBody(item.text))
            sb.appendLine()
        }
        return sb.toString()
    }
}
