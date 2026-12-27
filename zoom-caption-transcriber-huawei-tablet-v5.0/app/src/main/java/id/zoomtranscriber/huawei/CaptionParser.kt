package id.zoomtranscriber.huawei

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class OcrLine(
    val y: Int,
    val h: Int,
    val text: String,
    val x: Int = 0
)

data class ParsedCaption(
    val speaker: String,
    val initials: String,
    val text: String
)

enum class UtteranceMatchKind {
    NONE,
    EXACT,
    PREFIX_GROWTH,
    RETROACTIVE_EDIT,
    SLIDING_OVERLAP
}

data class UtteranceMatch(
    val kind: UtteranceMatchKind,
    val overlapWords: Int = 0
)

/**
 * Parser, normalisasi pembicara, dan deteksi evolusi kalimat untuk transkrip Zoom real-time.
 * Ditingkatkan dengan:
 * - Rekonstruksi baris horizontal `(y, x)` agar teks terpisah kolom tidak tertukar urutannya.
 * - Proteksi ketat pemisah titik dua (`:`) terhadap jam (`10:30`), rasio (`16:9`), URL (`https://`),
 *   dan penanda wacana (`Catatan:`, `Note:`, `Agenda:`).
 * - Dukungan nama Indonesia & Zoom (`Dr. Budi Santoso`, `Budi, S.Kom.`, `Fairuz (Host, me)`).
 * - Klasifikasi kecocokan kalimat + penyambungan sliding-window (tanpa kehilangan kata saat Zoom scroll).
 */
object CaptionParser {

    private const val MAX_LEVENSHTEIN_LEN = 320
    private const val SIMILARITY_THRESHOLD = 0.58
    private const val TERMINATED_SIMILARITY_THRESHOLD = 0.78

    private val SENTENCE_TERMINATORS = charArrayOf('.', '?', '!')

    private val EXCLUDED_INITIAL_WORDS = setOf(
        // Kata 2 huruf Indonesia & Inggris umum
        "DI", "KE", "YA", "IA", "NI", "TU", "SI", "OH", "IN", "OK",
        "TO", "OF", "AT", "BY", "OR", "IF", "IS", "IT", "WE", "HE", "NO", "SO", "UP",
        "AM", "AN", "AS", "BE", "DO", "GO", "HI", "ME", "MY", "ON", "US", "AH", "UM", "UH",
        // Akronim teknologi / bisnis / Indonesia umum
        "AI", "UI", "UX", "QA", "HR", "PM", "PR", "PT", "CV", "WA", "IG", "DB",
        "OS", "IP", "ML", "CI", "CD", "QR", "HP", "TV", "PC", "SD", "RI", "ID", "VP"
    )

    private val COLON_DISCOURSE_BLACKLIST = setOf(
        "catatan", "note", "notes", "warning", "perhatian", "penting", "contoh", "contohnya",
        "artinya", "maksudnya", "kesimpulan", "kesimpulannya", "agenda", "pertama", "kedua",
        "ketiga", "summary", "ringkasan", "update", "reminder", "pengingat", "info", "informasi",
        "tips", "step", "langkah", "hasil", "hasilnya", "soal", "jawaban", "tanya", "jawab",
        "misal", "misalnya", "yaitu", "yakni", "status", "error", "alert", "pesan", "topik",
        "poin", "point", "target", "jadwal", "schedule", "oke", "baik", "jadi", "nah"
    )

    private val SENTENCE_OPENER_STOPWORDS = setOf(
        "saya", "aku", "kita", "kami", "anda", "kamu", "mereka", "dia", "beliau",
        "ini", "itu", "yang", "kalau", "jika", "bila", "karena", "sebab", "jadi", "maka",
        "tapi", "tetapi", "namun", "atau", "dan", "untuk", "dengan", "pada", "dari", "dalam",
        "menurut", "selamat", "terima", "halo", "hai", "mohon", "tolong", "silakan", "baik",
        "oke", "sudah", "belum", "akan", "sedang", "masih", "bisa", "dapat", "harus", "perlu",
        "the", "this", "that", "these", "those", "we", "you", "they", "he", "she", "it",
        "so", "but", "and", "when", "if", "because", "according", "hello", "please", "thank",
        "thanks", "okay", "sure", "well", "now", "here", "there", "let", "lets", "let's"
    )

    private val NAME_PARTICLES = setOf("bin", "binti", "van", "von", "de", "del", "da", "di", "al", "el", "la")

    private val HONORIFIC_TOKENS = setOf(
        "dr", "prof", "ir", "h", "hj", "kh", "mr", "mrs", "ms", "miss", "sir", "ust", "ustadz", "pak", "bu", "ibu", "bapak"
    )

    private val DEGREE_TOKENS = setOf(
        "s.kom", "s.t", "s.e", "s.h", "s.pd", "s.si", "s.sos", "s.ked", "s.psi",
        "m.t", "m.kom", "m.sc", "m.ba", "m.m", "m.pd", "m.si", "m.h", "m.eng",
        "ph.d", "phd", "md", "mba", "sp.a", "sp.pd", "st", "se", "sh", "mt", "mm"
    )

    private val KNOWN_ROLE_LABELS = setOf("host", "co-host", "cohost", "moderator", "admin", "panelist", "presenter", "guest", "me", "you")

    private val ZOOM_TAG_REGEX = Regex("\\s*\\((?:host|co-?host|you|me|guest|host,\\s*me|me,\\s*host|panelist|interpreter|translator)\\)\\s*", RegexOption.IGNORE_CASE)
    private val PAREN_BLOCK_REGEX = Regex("\\([^)]*\\)")
    private val LEADING_NOISE_REGEX = Regex("^[^\\p{L}\\p{N}\"“‘($@#\\[]+")
    private val TRAILING_NOISE_REGEX = Regex("[^\\p{L}\\p{N}.?!,…\"'”’)%\\]]+$")
    private val NON_WORD_REGEX = Regex("[^\\p{L}\\p{N}\\s]")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun endsWithTerminalPunctuation(text: String): Boolean {
        val last = text.trimEnd().lastOrNull() ?: return false
        return last in SENTENCE_TERMINATORS
    }

    fun stripZoomRoleTags(speaker: String): String {
        return speaker.replace(ZOOM_TAG_REGEX, " ")
            .split(MULTI_SPACE_REGEX)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .trim()
    }

    fun normalizeSpeakerKey(speaker: String?): String {
        val stripped = stripZoomRoleTags(speaker.orEmpty())
            .replace(PAREN_BLOCK_REGEX, " ")
            .lowercase(Locale.ROOT)
        val tokens = stripped.replace(NON_WORD_REGEX, " ")
            .split(MULTI_SPACE_REGEX)
            .filter { it.isNotEmpty() && it !in HONORIFIC_TOKENS }
        return tokens.joinToString(" ").trim()
    }

    /**
     * Membandingkan dua label pembicara lintas-engine (mis. `"Fairuz Zahran (Host)"` vs `"Fairuz Zahran"`
     * vs `"FZ"` vs OCR typo 1 huruf `"Fairuz Zahram"`).
     */
    fun areSameSpeaker(a: String, b: String): Boolean {
        if (a.equals(b, ignoreCase = true)) return true
        val normA = normalizeSpeakerKey(a)
        val normB = normalizeSpeakerKey(b)
        if (normA.isEmpty() || normB.isEmpty()) return false
        if (normA == normB) return true

        // Cek apakah salah satunya adalah inisial 2 huruf dari nama lengkap lainnya (mis. "FZ" <-> "Fairuz Zahran")
        val aClean = stripZoomRoleTags(a).trim()
        val bClean = stripZoomRoleTags(b).trim()
        if (aClean.length == 2 && aClean.all { it.isLetter() } && getInitials(b).equals(aClean, ignoreCase = true)) {
            return true
        }
        if (bClean.length == 2 && bClean.all { it.isLetter() } && getInitials(a).equals(bClean, ignoreCase = true)) {
            return true
        }

        // Toleransi 1-2 typo OCR pada nama >= 5 karakter
        if (normA.length >= 5 && normB.length >= 5) {
            return similarityRatio(normA, normB) >= 0.80
        }
        return false
    }

    /**
     * Pilih representasi nama pembicara yang lebih lengkap & informatif (mis. `"Fairuz Zahran"`
     * mengalahkan `"Pembicara"` atau inisial singkat `"FZ"`).
     */
    fun pickBetterSpeakerName(existing: String, incoming: String): String {
        if (existing == "Pembicara" && incoming != "Pembicara") return incoming
        if (incoming == "Pembicara") return existing
        val exCore = stripZoomRoleTags(existing)
        val inCore = stripZoomRoleTags(incoming)
        val exIsShortInitials = exCore.length <= 3 && !exCore.contains(' ')
        val inIsShortInitials = inCore.length <= 3 && !inCore.contains(' ')
        if (exIsShortInitials && !inIsShortInitials) return incoming
        if (inIsShortInitials && !exIsShortInitials) return existing
        // Jika keduanya nama lengkap dan setara, pilih yang lebih bersih/panjang bila tidak hanya tambah tag
        return if (inCore.length > exCore.length + 2) incoming else existing
    }

    fun getInitials(name: String?): String {
        val withoutParens = stripZoomRoleTags((name ?: "").trim())
            .replace(PAREN_BLOCK_REGEX, " ")
            .trim()
        val clean = withoutParens.ifEmpty { (name ?: "").trim() }
        if (clean.isEmpty()) return "P"

        val rawTokens = clean.split(MULTI_SPACE_REGEX).mapNotNull { token ->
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

        if (rawTokens.isEmpty()) return "P"

        // Lewati gelar depan (Dr., Prof., Ir., H., Mr., dll.) bila masih ada token nama setelahnya
        val nameTokens = rawTokens.dropWhile { it.lowercase(Locale.ROOT) in HONORIFIC_TOKENS }
            .ifEmpty { rawTokens }
        val filteredTokens = nameTokens.filterIndexed { idx, tok ->
            idx == 0 || tok.lowercase(Locale.ROOT) !in DEGREE_TOKENS
        }.ifEmpty { nameTokens }

        if (filteredTokens.size == 1) {
            val single = filteredTokens[0]
            val cpCount = single.codePointCount(0, single.length)
            if (cpCount <= 3) {
                return single.uppercase(Locale.ROOT)
            }
            return takeCodePoints(single, 2).uppercase(Locale.ROOT)
        }
        val first = takeCodePoints(filteredTokens[0], 1)
        val second = takeCodePoints(filteredTokens[1], 1)
        return (first + second).uppercase(Locale.ROOT)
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
        val cleaned = text.lowercase(Locale.ROOT).replace(NON_WORD_REGEX, " ")
        return cleaned.split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /**
     * Mengklasifikasikan relasi antara `oldText` (yang sudah tersimpan) dan `newText` (yang baru masuk):
     * - `EXACT`: identik setelah normalisasi (caption diam di layar → jangan buat duplikat!).
     * - `PREFIX_GROWTH`: lanjutan langsung atau flicker prefix lebih pendek.
     * - `RETROACTIVE_EDIT`: koreksi ASR retroaktif di tengah/awal kalimat yang sama.
     * - `SLIDING_OVERLAP`: kotak caption Zoom bergeser (drop baris atas, tambah kata bawah) → perlu di-stitch!
     * - `NONE`: kalimat baru yang terpisah.
     */
    fun classifyUtteranceMatch(oldText: String, newText: String): UtteranceMatch {
        val nOld = normalizeForMatch(oldText)
        val nNew = normalizeForMatch(newText)
        if (nOld.isEmpty() || nNew.isEmpty()) return UtteranceMatch(UtteranceMatchKind.NONE)
        if (nOld == nNew) return UtteranceMatch(UtteranceMatchKind.EXACT)

        // Cek prefix langsung (mis. kalimat terus tumbuh atau flicker sementara lebih pendek)
        if (nNew.startsWith(nOld) || nOld.startsWith(nNew)) {
            return UtteranceMatch(UtteranceMatchKind.PREFIX_GROWTH)
        }

        val oldWords = nOld.split(" ")
        val newWords = nNew.split(" ")
        val oldTerminated = endsWithTerminalPunctuation(oldText)

        // Cek sliding window overlap lebih dulu (kalimat bergeser di kotak caption Zoom)
        val maxK = min(min(oldWords.size, newWords.size), 9)
        for (k in maxK downTo 2) {
            if (oldWords.takeLast(k) == newWords.take(k)) {
                // Pastikan benar-benar bergeser maju (bukan sekadar mengulang kalimat pendek yang sama persis)
                if (newWords.size > k || oldWords.size > k) {
                    return UtteranceMatch(UtteranceMatchKind.SLIDING_OVERLAP, overlapWords = k)
                }
            }
        }

        // Bila kalimat lama SUDAH berakhir dengan tanda akhir kalimat (. ? !),
        // jangan pakai pencocokan prefix 1-2 kata longgar (cegah menimpa kalimat baru "Saya setuju...")
        if (oldTerminated) {
            if (similarityRatio(nOld, nNew) >= TERMINATED_SIMILARITY_THRESHOLD) {
                return UtteranceMatch(UtteranceMatchKind.RETROACTIVE_EDIT)
            }
            // Juga izinkan lanjutan bila seluruh kata lama (>=3) termuat berurutan di awal kalimat baru
            if (oldWords.size >= 3 && newWords.size > oldWords.size &&
                orderedPrefixContainment(oldWords, newWords) >= 0.85
            ) {
                return UtteranceMatch(UtteranceMatchKind.RETROACTIVE_EDIT)
            }
            return UtteranceMatch(UtteranceMatchKind.NONE)
        }

        // Kalimat masih berjalan (belum ditutup tanda akhir kalimat)
        if (oldWords.size >= 3 && newWords.size >= 3 && oldWords.take(3) == newWords.take(3)) {
            return UtteranceMatch(UtteranceMatchKind.PREFIX_GROWTH)
        }
        if (oldWords.size in 2..5 && newWords.size >= 2 && oldWords.take(2) == newWords.take(2)) {
            return UtteranceMatch(UtteranceMatchKind.PREFIX_GROWTH)
        }
        if (oldWords.size <= 2 && oldWords.first() == newWords.first() && oldWords.first().length >= 3) {
            return UtteranceMatch(UtteranceMatchKind.PREFIX_GROWTH)
        }

        if (similarityRatio(nOld, nNew) >= SIMILARITY_THRESHOLD) {
            return UtteranceMatch(UtteranceMatchKind.RETROACTIVE_EDIT)
        }

        // Koreksi ASR di awal kalimat sambil terus menambah kata (mis. "Zoom nya putus" -> "Zoomnya putus tadi...")
        if (nNew.length > nOld.length && oldWords.size >= 2) {
            val prefixSlice = nNew.take(min(nNew.length, (nOld.length * 1.18).toInt().coerceAtLeast(nOld.length)))
            if (similarityRatio(nOld, prefixSlice) >= 0.72) {
                return UtteranceMatch(UtteranceMatchKind.RETROACTIVE_EDIT)
            }
            if (oldWords.size >= 3 && orderedPrefixContainment(oldWords, newWords) >= 0.72) {
                return UtteranceMatch(UtteranceMatchKind.RETROACTIVE_EDIT)
            }
        }

        return UtteranceMatch(UtteranceMatchKind.NONE)
    }

    /**
     * Menyambung kalimat lama dengan jendela geser baru (sliding-window stitching) agar kata
     * awal pada monolog panjang tidak pernah hilang saat Zoom men-scroll teks lama ke atas.
     */
    fun stitchSlidingUtterance(existingText: String, newText: String, overlapWords: Int): String {
        if (overlapWords <= 0) return newText
        val existingRaw = existingText.trim().split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }
        val newRaw = newText.trim().split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }
        if (newRaw.size <= overlapWords) return existingText

        val existingTailNorm = existingRaw.takeLast(overlapWords).map { normalizeForMatch(it) }
        val newHeadNorm = newRaw.take(overlapWords).map { normalizeForMatch(it) }
        return if (existingTailNorm == newHeadNorm) {
            // Pertahankan prefiks kalimat lama + pakai tanda baca terbaru di area overlap + sambung ekor baru
            val prefixPart = existingRaw.dropLast(overlapWords)
            (prefixPart + newRaw).joinToString(" ").trim()
        } else {
            val appendedTail = newRaw.drop(overlapWords)
            if (appendedTail.isEmpty()) existingText else "$existingText ${appendedTail.joinToString(" ")}".trim()
        }
    }

    /**
     * Cek apakah `newText` adalah kelanjutan/perubahan real-time dari kalimat `oldText` yang sedang diucapkan.
     */
    fun isSameEvolvingUtterance(oldText: String, newText: String): Boolean {
        return classifyUtteranceMatch(oldText, newText).kind != UtteranceMatchKind.NONE
    }

    private fun orderedPrefixContainment(oldWords: List<String>, newWords: List<String>): Double {
        if (oldWords.isEmpty() || newWords.isEmpty()) return 0.0
        val searchLimit = min(newWords.size, oldWords.size + 4)
        var matched = 0
        var newIdx = 0
        for (w in oldWords) {
            var found = -1
            for (j in newIdx until searchLimit) {
                if (newWords[j] == w || (w.length >= 4 && newWords[j].length >= 4 && levenshteinDistance(w, newWords[j]) <= 1)) {
                    found = j
                    break
                }
            }
            if (found != -1) {
                matched++
                newIdx = found + 1
            }
        }
        return matched.toDouble() / oldWords.size.toDouble()
    }

    private fun similarityRatio(s1: String, s2: String): Double {
        val maxLen = max(s1.length, s2.length)
        if (maxLen == 0) return 1.0
        val minLen = min(s1.length, s2.length)
        if (minLen.toDouble() / maxLen.toDouble() < SIMILARITY_THRESHOLD) return 0.0

        // Jika string panjang (>320), bandingkan ekor terbaru agar perubahan di ujung kalimat tetap terdeteksi
        val a = if (s1.length > MAX_LEVENSHTEIN_LEN) s1.takeLast(MAX_LEVENSHTEIN_LEN) else s1
        val b = if (s2.length > MAX_LEVENSHTEIN_LEN) s2.takeLast(MAX_LEVENSHTEIN_LEN) else s2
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

    private val SELF_TIMESTAMP_ECHO_REGEX = Regex("\\b\\d{1,2}:\\d{2}\\b.*\\b(?:PE|Pembicara)\\b", RegexOption.IGNORE_CASE)
    private val ZERO_O_SOUP_REGEX = Regex("^[O0Il1|\\s]+$")
    private val ARTIFACT_CHARS = charArrayOf('|', '\\', '~', '^', '_', '[', ']', '{', '}')

    fun isSelfUiNoise(text: String): Boolean {
        if ("Zoom Caption Transcriber" in text ||
            "Zoom Transcriber" in text ||
            "Bidik Langsung" in text ||
            "Bidik 1x Sentuh" in text ||
            "Transcriber Live" in text ||
            "Menunggu teks caption Zoom" in text ||
            "Auto-Caption Siap" in text ||
            "Zoom Live · TWS Siap" in text ||
            "Siap Mencatat Rapat Zoom" in text ||
            "Aktifkan Auto-Caption" in text ||
            "Atur Sumber Auto-Caption" in text ||
            "Siap Rekam · Ketuk Play" in text
        ) return true

        // Deteksi pantulan daftar transkrip sendiri ("Pembicara ... 12:11 ... PE ... Pembicara")
        val lower = text.lowercase(Locale.ROOT)
        val firstPembicara = lower.indexOf("pembicara")
        if (firstPembicara >= 0 && lower.indexOf("pembicara", firstPembicara + 9) >= 0) {
            return true
        }
        if (SELF_TIMESTAMP_ECHO_REGEX.containsMatchIn(text)) {
            return true
        }
        return false
    }

    /**
     * Menyaring artefak halusinasi OCR (mis. `"PemUIcara ZIO TPE PreLDLaLa I"`, `"i2:|| |L PE"`, `"O0 O0"`,
     * `"rieLULALA I"`) tanpa pernah membuang kalimat Indonesia/Inggris normal, angka, akronim (`API`, `TWS`),
     * atau nama merek camelCase standar (`YouTube`, `WhatsApp`, `iOS`).
     */
    fun isGarbledOcrNoise(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        if (ZERO_O_SOUP_REGEX.matches(trimmed)) return true

        val nonSpace = trimmed.filter { !it.isWhitespace() }
        if (nonSpace.isEmpty()) return true
        val artifactCount = nonSpace.count { it in ARTIFACT_CHARS }
        if (artifactCount >= 2 && artifactCount.toDouble() / nonSpace.length >= 0.12) {
            return true
        }

        val words = trimmed.split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true

        var garbledWords = 0
        var severeGarbledWords = 0
        for (rawWord in words) {
            val w = rawWord.trim('.', ',', '?', '!', ':', ';', '"', '\'', '(', ')')
            if (w.isEmpty()) continue

            // Token dengan simbol pipa/artefak internal seperti "i2:||", "|L", "I2|P"
            if (w.any { it in ARTIFACT_CHARS }) {
                garbledWords++
                continue
            }

            // Campuran huruf dan angka aneh pada token pendek non-model/non-tanggal (mis. "O0", "l2", "I2")
            val hasLetter = w.any { it.isLetter() }
            val hasDigit = w.any { it.isDigit() }
            if (hasLetter && hasDigit && w.length <= 4 && ZERO_O_SOUP_REGEX.matches(w)) {
                garbledWords++
                continue
            }

            if (w.length >= 4 && w.all { it.isLetter() }) {
                val allUpper = w.all { it.isUpperCase() }
                val allLower = w.all { it.isLowerCase() }
                if (!allUpper && !allLower) {
                    var transitionsAfterFirst = 0
                    var upperRunAfterLower = 0
                    var currentUpperRun = 0
                    var seenLower = w[0].isLowerCase()
                    for (idx in 1 until w.length) {
                        val prevUpper = w[idx - 1].isUpperCase()
                        val curUpper = w[idx].isUpperCase()
                        if (idx >= 2 && prevUpper != curUpper) {
                            transitionsAfterFirst++
                        }
                        if (curUpper) {
                            if (seenLower) {
                                currentUpperRun++
                                if (currentUpperRun > upperRunAfterLower) {
                                    upperRunAfterLower = currentUpperRun
                                }
                            }
                        } else {
                            seenLower = true
                            currentUpperRun = 0
                        }
                    }
                    // Kata rusak berat seperti "PreLDLaLa", "rieLULALA", "PemUIcara", "lziOL"
                    if (transitionsAfterFirst >= 3 || upperRunAfterLower >= 2) {
                        // Kecualikan merek pendek seperti "iOS", "eSIM", "mRNA" (panjang <= 4 & mulai 1 huruf kecil)
                        val isShortLowerPrefixAcronym = w.length <= 4 && w[0].isLowerCase() && w.drop(1).all { it.isUpperCase() }
                        if (!isShortLowerPrefixAcronym) {
                            garbledWords++
                            severeGarbledWords++
                        }
                    } else if (transitionsAfterFirst >= 2) {
                        // CamelCase seperti "PempIcara" / "relulLala" (hitung sebagai sinyal lemah saja)
                        garbledWords++
                    }
                }
            }
        }

        if (severeGarbledWords >= 2) return true
        if (severeGarbledWords >= 1 && words.size <= 3) return true
        if (words.size <= 8 && garbledWords >= 2 && garbledWords.toDouble() / words.size >= 0.50) {
            return true
        }
        return false
    }

    private fun isValidSpeakerCandidate(
        rawCandidate: String,
        allowRoleTagBoost: Boolean,
        headerSmallerThanBody: Boolean = false
    ): Boolean {
        val candidate = rawCandidate.trim()
        if (candidate.length !in 2..46) return false
        if (!candidate.any { it.isLetter() }) return false
        // Tolak tanda baca kalimat atau angka di akhir kandidat (mis. "Pukul 10", "Rasio 16")
        if (candidate.any { it in charArrayOf('?', '!', ';', ':') }) return false
        if (candidate.last().isDigit() || candidate.endsWith(',')) return false

        val hasZoomTag = ZOOM_TAG_REGEX.containsMatchIn(candidate)
        val core = stripZoomRoleTags(candidate).replace(PAREN_BLOCK_REGEX, " ").trim()
        if (core.length < 2) return false

        val words = core.split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }
        if (words.size !in 1..6) return false

        val firstLower = words.first().trim(',', '.').lowercase(Locale.ROOT)
        if (firstLower in COLON_DISCOURSE_BLACKLIST && !hasZoomTag) return false
        if (words.size >= 2 && firstLower in SENTENCE_OPENER_STOPWORDS && !hasZoomTag && !headerSmallerThanBody) {
            return false
        }

        // Validasi tanda baca yang diperbolehkan pada nama (hanya titik gelar/inisial & koma sebelum gelar)
        for (w in words) {
            val cleanNoComma = w.trimEnd(',')
            val lowerNoDot = cleanNoComma.trimEnd('.').lowercase(Locale.ROOT)
            if (cleanNoComma.contains('.')) {
                val isTitleOrDegree = lowerNoDot in HONORIFIC_TOKENS ||
                    cleanNoComma.lowercase(Locale.ROOT).trimEnd('.') in DEGREE_TOKENS ||
                    (cleanNoComma.length == 2 && cleanNoComma[0].isLetter() && cleanNoComma[1] == '.')
                if (!isTitleOrDegree) return false
            }
            if (w.contains(',') && words.indexOf(w) == words.lastIndex) return false
        }

        // Jika memiliki tag resmi Zoom `(Host)/(You)` atau peran eksplisit
        if (allowRoleTagBoost && (hasZoomTag || core.lowercase(Locale.ROOT) in KNOWN_ROLE_LABELS)) {
            return true
        }

        // Cek pola kapitalisasi nama orang (Title Case / ALL-CAPS, izinkan partikel bin/binti/van/de)
        var nonParticleWords = 0
        var capitalizedWords = 0
        for (w in words) {
            val trimmed = w.trim(',', '.')
            if (trimmed.isEmpty()) continue
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower in NAME_PARTICLES) continue
            nonParticleWords++
            if (trimmed.first().isUpperCase()) {
                capitalizedWords++
            }
        }
        if (nonParticleWords == 0) return false
        if (headerSmallerThanBody && capitalizedWords >= 1) return true
        if (nonParticleWords == 1) return capitalizedWords == 1
        return capitalizedWords.toDouble() / nonParticleWords.toDouble() >= 0.65
    }

    /**
     * Cek apakah baris dimulai dengan pola `"Nama Pembicara: teks kalimat"` yang valid
     * (menghindari timestamp `"10:30"`, rasio `"16:9"`, URL `"https://..."`, dan `"Catatan: ..."`).
     */
    private fun extractLeadingSpeakerColon(text: String): Pair<String, String>? {
        val searchWindow = text.take(48)
        val colonIdx = searchWindow.indexOf(':')
        if (colonIdx <= 1 || colonIdx >= text.length - 1) return null
        // Wajib diikuti spasi agar jam (`10:30`), rasio (`16:9`), dan URL (`https://`) 100% ditolak
        if (text[colonIdx + 1] != ' ') return null
        if (text[colonIdx - 1].isDigit()) return null

        val spkCand = text.substring(0, colonIdx).trim()
        val rem = text.substring(colonIdx + 1).trim()
        if (rem.length < 2) return null
        if (!isValidSpeakerCandidate(spkCand, allowRoleTagBoost = true)) return null
        return spkCand to rem
    }

    private fun isTwoLetterInitialsPrefix(firstWord: String): Boolean {
        return firstWord.length == 2 &&
            firstWord.all { it.isUpperCase() && it.isLetter() } &&
            firstWord !in EXCLUDED_INITIAL_WORDS
    }

    /**
     * Mengelompokkan fragmen OCR pada garis horizontal yang sama (berdasarkan irisan vertikal `y..y+h`),
     * lalu mengurutkannya dari kiri ke kanan (`x`) agar tidak pernah terbalik urutannya.
     */
    private fun mergeHorizontalRows(lines: List<OcrLine>): List<OcrLine> {
        if (lines.size <= 1) return lines
        val sorted = lines.sortedWith(compareBy<OcrLine> { it.y }.thenBy { it.x })
        val rowGroups = mutableListOf<MutableList<OcrLine>>()

        for (line in sorted) {
            val lineCenterY = line.y + line.h / 2.0
            val matchedRow = rowGroups.lastOrNull()?.takeIf { row ->
                val ref = row.first()
                val refCenterY = ref.y + ref.h / 2.0
                val tol = min(ref.h, line.h) * 0.55
                abs(lineCenterY - refCenterY) <= tol
            }
            if (matchedRow != null) {
                matchedRow.add(line)
            } else {
                rowGroups.add(mutableListOf(line))
            }
        }

        return rowGroups.map { row ->
            if (row.size == 1) {
                row.first()
            } else {
                val ordered = row.sortedBy { it.x }
                val minY = ordered.minOf { it.y }
                val maxBottom = ordered.maxOf { it.y + it.h }
                val minX = ordered.minOf { it.x }
                val joined = ordered.joinToString(" ") { it.text }.trim()
                OcrLine(y = minY, h = max(10, maxBottom - minY), text = joined, x = minX)
            }
        }
    }

    /**
     * Mengubah daftar baris OCR / Accessibility menjadi daftar Item Caption lengkap dengan pemisahan Nama Pembicara.
     */
    fun parseOcrLinesToItems(ocrLines: List<OcrLine>): List<ParsedCaption> {
        if (ocrLines.isEmpty()) return emptyList()

        // Pertahankan fragmen mentah (termasuk ':' di akhir nama seperti "Fairuz Zahran:") saat menggabungkan baris horizontal
        val rawFragments = ocrLines.mapNotNull { l ->
            val trimmed = l.text.trim()
            if (trimmed.isNotEmpty()) {
                OcrLine(y = l.y, h = max(10, l.h), text = trimmed, x = l.x)
            } else null
        }

        if (rawFragments.isEmpty()) return emptyList()
        val mergedRows = mergeHorizontalRows(rawFragments).mapNotNull { row ->
            val txt = cleanOcrLineText(row.text)
            if (txt.length >= 2 && txt.any { it.isLetter() }) {
                OcrLine(y = row.y, h = row.h, text = txt, x = row.x)
            } else null
        }
        if (mergedRows.isEmpty()) return emptyList()

        val blocks = mutableListOf<MutableList<OcrLine>>()
        var curBlock = mutableListOf(mergedRows.first())

        for (line in mergedRows.drop(1)) {
            val prev = curBlock.last()
            val gap = line.y - (prev.y + prev.h)
            val avgH = max(14.0, (prev.h + line.h) / 2.0)

            val words = line.text.split(" ")
            val firstWord = words.firstOrNull() ?: ""
            val secondWord = words.getOrNull(1) ?: ""
            val prevEndedSentence = endsWithTerminalPunctuation(prev.text)
            val startsWithExplicitColonSpeaker = extractLeadingSpeakerColon(line.text) != null

            // Hindari memotong kalimat di tengah karena akronim 2 huruf (mis. "AI dan machine learning")
            val startsWithAvatarInitials = (
                words.size >= 2 &&
                    isTwoLetterInitialsPrefix(firstWord) &&
                    (prevEndedSentence || gap > avgH * 0.45) &&
                    secondWord.firstOrNull()?.isUpperCase() == true
                )

            if (gap > avgH * 0.85 || startsWithExplicitColonSpeaker || startsWithAvatarInitials) {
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

            // Cek apakah baris pertama adalah Header Nama Pembicara (mis. "Fairuz Zahran", "Dr. Budi Santoso", "Budi (Host)")
            if (block.size >= 2) {
                val firstTxt = block[0].text
                val headerSmaller = block[0].h <= block[1].h * 0.90
                if (
                    block[0].h <= block[1].h * 1.15 &&
                    extractLeadingSpeakerColon(firstTxt) == null &&
                    isValidSpeakerCandidate(
                        rawCandidate = firstTxt,
                        allowRoleTagBoost = true,
                        headerSmallerThanBody = headerSmaller
                    )
                ) {
                    speaker = firstTxt
                    textLines = block.drop(1)
                }
            }

            var fullText = cleanOcrLineText(textLines.joinToString(" ") { it.text })
            if (fullText.length < 2) continue
            if (isSelfUiNoise(fullText) || isGarbledOcrNoise(fullText)) continue

            // Cek pola "Nama: Kalimat" hanya jika pembicara belum terdeteksi dari header
            if (speaker == "Pembicara") {
                val colonSplit = extractLeadingSpeakerColon(fullText)
                if (colonSplit != null) {
                    speaker = colonSplit.first
                    fullText = colonSplit.second
                }
            }

            // Cek pola badge inisial 2 huruf di depan (mis. "FZ Selamat pagi") — hindari akronim kalimat umum
            if (speaker == "Pembicara") {
                val tokens = fullText.split(" ", limit = 2)
                if (
                    tokens.size == 2 &&
                    isTwoLetterInitialsPrefix(tokens[0]) &&
                    tokens[1].trim().firstOrNull()?.isUpperCase() == true
                ) {
                    speaker = tokens[0]
                    fullText = tokens[1].trim()
                }
            }

            if (fullText.length >= 2 && !isSelfUiNoise(fullText) && !isGarbledOcrNoise(fullText)) {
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
