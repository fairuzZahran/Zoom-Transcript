package id.zoomtranscriber.huawei

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class OcrLine(
    val y: Int,
    val h: Int,
    val text: String
)

data class ParsedCaption(
    val speaker: String,
    val initials: String,
    val text: String
)

/**
 * Port 1:1 dari fungsi-fungsi parser & deduplikasi cerdas di `app_desktop.py`,
 * ditingkatkan dengan dukungan karakter Unicode penuh (code-point safe), proteksi
 * timestamp berkolon, dan batas kompleksitas Levenshtein agar aman terhadap payload besar.
 */
object CaptionParser {

    private const val MAX_LEVENSHTEIN_LEN = 320
    private const val SIMILARITY_THRESHOLD = 0.58

    private val EXCLUDED_INITIAL_WORDS = setOf(
        "DI", "KE", "YA", "IA", "NI", "TU", "SI", "OH", "IN", "OK",
        "TO", "OF", "AT", "BY", "OR", "IF", "IS", "IT", "WE", "HE", "NO", "SO", "UP"
    )

    private val LEADING_NOISE_REGEX = Regex("^[^\\p{L}\\p{N}\"“‘(]+")
    private val TRAILING_NOISE_REGEX = Regex("[^\\p{L}\\p{N}.?!,\"'”’)%]+$")
    private val NON_WORD_REGEX = Regex("[^\\p{L}\\p{N}\\s]")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun getInitials(name: String?): String {
        val clean = (name ?: "").trim()
        if (clean.isEmpty()) return "P"

        // Ekstrak hanya token alfanumerik (aman terhadap emoji / surrogate pair UTF-16)
        val tokens = clean.split(MULTI_SPACE_REGEX).mapNotNull { token ->
            val lettersOrDigits = buildString {
                var i = 0
                while (i < token.length) {
                    val cp = token.codePointAt(i)
                    if (Character.isLetterOrDigit(cp)) {
                        appendCodePoint(cp)
                    }
                    i += Character.charCount(cp)
                }
            }
            lettersOrDigits.ifEmpty { null }
        }

        if (tokens.isEmpty()) return "P"
        if (tokens.size == 1) {
            val single = tokens[0]
            val cpCount = single.codePointCount(0, single.length)
            if (cpCount <= 3) {
                return single.uppercase(Locale.getDefault())
            }
            return takeCodePoints(single, 2).uppercase(Locale.getDefault())
        }
        val first = takeCodePoints(tokens[0], 1)
        val second = takeCodePoints(tokens[1], 1)
        return (first + second).uppercase(Locale.getDefault())
    }

    private fun takeCodePoints(str: String, count: Int): String {
        if (str.isEmpty() || count <= 0) return ""
        val endIdx = str.offsetByCodePoints(0, min(count, str.codePointCount(0, str.length)))
        return str.substring(0, endIdx)
    }

    fun cleanOcrLineText(text: String?): String {
        if (text.isNullOrBlank()) return ""
        var cleaned = text.replace(LEADING_NOISE_REGEX, "").trim()
        cleaned = cleaned.replace(TRAILING_NOISE_REGEX, "").trim()
        return cleaned.split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }.joinToString(" ")
    }

    fun normalizeForMatch(text: String?): String {
        if (text.isNullOrBlank()) return ""
        val cleaned = text.lowercase(Locale.getDefault()).replace(NON_WORD_REGEX, " ")
        return cleaned.split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /**
     * Cek apakah `newText` adalah kelanjutan/perubahan real-time dari kalimat `oldText` yang sedang diucapkan.
     */
    fun isSameEvolvingUtterance(oldText: String, newText: String): Boolean {
        val nOld = normalizeForMatch(oldText)
        val nNew = normalizeForMatch(newText)
        if (nOld.isEmpty() || nNew.isEmpty()) return false
        if (nOld == nNew) return true
        if (nNew.startsWith(nOld) || nOld.startsWith(nNew)) return true

        val oldWords = nOld.split(" ")
        val newWords = nNew.split(" ")

        // Hanya anggap prefix sama jika minimal 3 kata cocok, atau 2 kata saat kalimat masih pendek (<= 5 kata)
        if (oldWords.size >= 3 && newWords.size >= 3 && oldWords.take(3) == newWords.take(3)) {
            return true
        }
        if (oldWords.size in 2..5 && newWords.size >= 2 && oldWords.take(2) == newWords.take(2)) {
            return true
        }
        if (oldWords.size <= 2 && oldWords.first() == newWords.first() && oldWords.first().length >= 3) {
            return true
        }

        if (similarityRatio(nOld, nNew) >= SIMILARITY_THRESHOLD) {
            return true
        }

        // Cek sliding window overlap (kalimat bergeser di kotak caption Zoom)
        val maxK = min(min(oldWords.size, newWords.size), 7)
        for (k in maxK downTo 2) {
            if (oldWords.takeLast(k) == newWords.take(k)) {
                return true
            }
        }
        return false
    }

    private fun similarityRatio(s1: String, s2: String): Double {
        val maxLen = max(s1.length, s2.length)
        if (maxLen == 0) return 1.0
        val minLen = min(s1.length, s2.length)
        // Short-circuit cepat: jika rasio panjang saja < threshold, mustahil mencapai threshold
        if (minLen.toDouble() / maxLen.toDouble() < SIMILARITY_THRESHOLD) return 0.0

        val a = if (s1.length > MAX_LEVENSHTEIN_LEN) s1.take(MAX_LEVENSHTEIN_LEN) else s1
        val b = if (s2.length > MAX_LEVENSHTEIN_LEN) s2.take(MAX_LEVENSHTEIN_LEN) else s2
        val boundedMax = max(a.length, b.length)
        val dist = levenshteinDistance(a, b)
        return (boundedMax - dist).toDouble() / boundedMax.toDouble()
    }

    private fun levenshteinDistance(lhs: CharSequence, rhs: CharSequence): Int {
        val lhsLen = lhs.length
        val rhsLen = rhs.length
        var cost = IntArray(lhsLen + 1) { it }
        var newCost = IntArray(lhsLen + 1)
        for (i in 1..rhsLen) {
            newCost[0] = i
            for (j in 1..lhsLen) {
                val match = if (lhs[j - 1] == rhs[i - 1]) 0 else 1
                val costReplace = cost[j - 1] + match
                val costInsert = cost[j] + 1
                val costDelete = newCost[j - 1] + 1
                newCost[j] = min(min(costInsert, costDelete), costReplace)
            }
            val swap = cost
            cost = newCost
            newCost = swap
        }
        return cost[lhsLen]
    }

    private fun isSelfUiNoise(text: String): Boolean {
        return "Zoom Caption Transcriber" in text ||
            "Zoom Transcriber" in text ||
            "Bidik Langsung" in text ||
            "Bidik 1x Sentuh" in text ||
            "Transcriber Live" in text
    }

    /**
     * Mengubah daftar baris OCR menjadi daftar Item Caption lengkap dengan pemisahan Nama Pembicara.
     */
    fun parseOcrLinesToItems(ocrLines: List<OcrLine>): List<ParsedCaption> {
        if (ocrLines.isEmpty()) return emptyList()

        val validLines = ocrLines.mapNotNull { l ->
            val txt = cleanOcrLineText(l.text)
            if (txt.length >= 2 && txt.any { it.isLetter() }) {
                OcrLine(y = l.y, h = max(10, l.h), text = txt)
            } else null
        }.sortedBy { it.y }

        if (validLines.isEmpty()) return emptyList()

        val blocks = mutableListOf<MutableList<OcrLine>>()
        var curBlock = mutableListOf(validLines.first())

        for (line in validLines.drop(1)) {
            val prev = curBlock.last()
            val gap = line.y - (prev.y + prev.h)
            val avgH = max(14.0, (prev.h + line.h) / 2.0)

            val words = line.text.split(" ")
            val firstWord = words.firstOrNull() ?: ""
            val startsWithInitials = (
                words.size >= 2 &&
                    firstWord.length == 2 &&
                    firstWord.all { it.isUpperCase() && it.isLetter() } &&
                    firstWord !in EXCLUDED_INITIAL_WORDS
                )

            if (gap > avgH * 0.85 || startsWithInitials) {
                blocks.add(curBlock)
                curBlock = mutableListOf(line)
            } else {
                curBlock.add(line)
            }
        }
        if (curBlock.isNotEmpty()) {
            blocks.add(curBlock)
        }

        val items = mutableListOf<ParsedCaption>()
        for (block in blocks) {
            var speaker = "Pembicara"
            var textLines: List<OcrLine> = block

            // Cek apakah baris pertama adalah Nama Pembicara (misal: "Fairuz Zahran")
            if (block.size >= 2) {
                val firstTxt = block[0].text
                val firstWords = firstTxt.split(" ")
                val hasPunct = firstTxt.any { it in charArrayOf('.', '?', '!', ',', ':') }
                if (
                    firstWords.size in 1..4 &&
                    firstTxt.length <= 32 &&
                    !hasPunct &&
                    firstTxt.any { it.isLetter() } &&
                    block[0].h <= block[1].h * 1.15
                ) {
                    speaker = firstTxt
                    textLines = block.drop(1)
                }
            }

            var fullText = cleanOcrLineText(textLines.joinToString(" ") { it.text })
            if (fullText.length < 2) continue
            if (isSelfUiNoise(fullText)) continue

            // Cek pola "Nama: Kalimat" hanya jika pembicara belum terdeteksi dari header dan bukan timestamp (mis. "10:30")
            if (speaker == "Pembicara") {
                val colonIdx = fullText.take(30).indexOf(':')
                if (colonIdx > 1) {
                    val spkCand = fullText.substring(0, colonIdx).trim()
                    val rem = fullText.substring(colonIdx + 1).trim()
                    if (
                        spkCand.length in 2..28 &&
                        spkCand.any { it.isLetter() } &&
                        rem.isNotEmpty()
                    ) {
                        speaker = spkCand
                        fullText = rem
                    }
                }
            }

            if (speaker == "Pembicara") {
                val tokens = fullText.split(" ", limit = 2)
                if (
                    tokens.size == 2 &&
                    tokens[0].length == 2 &&
                    tokens[0].all { it.isUpperCase() && it.isLetter() } &&
                    tokens[0] !in EXCLUDED_INITIAL_WORDS
                ) {
                    speaker = tokens[0]
                    fullText = tokens[1].trim()
                }
            }

            if (fullText.length >= 2) {
                items.add(
                    ParsedCaption(
                        speaker = speaker,
                        initials = getInitials(speaker),
                        text = fullText
                    )
                )
            }
        }
        return items
    }
}
