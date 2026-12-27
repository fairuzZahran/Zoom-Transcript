package id.zoomtranscriber.huawei

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

data class HttpBridgeRequestHead(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val contentLength: Int
)

data class HttpBridgeRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String
)

class HttpBadRequestException(message: String) : IllegalArgumentException(message)
class HttpPayloadTooLargeException(message: String) : IllegalArgumentException(message)
class HttpUnsupportedTransferException(message: String) : IllegalArgumentException(message)
class HttpRequestTimeoutException(message: String) : IllegalStateException(message)

/**
 * Parser & formatter HTTP/1.1 berbasis byte yang diperkuat keamanannya untuk Local Browser Bridge (`127.0.0.1`).
 * Perlindungan yang diterapkan:
 * - Pembacaan dua fase (`readHeaders` → validasi `Host`/`Origin`/`Content-Type`/`Authorization` → `readBody`)
 *   sehingga klien tidak terautentikasi tidak dapat memaksa alokasi buffer body 512 KB.
 * - Penolakan duplikat header sensitif (`host`, `origin`, `authorization`, `content-type`, `content-length`).
 * - Anti-Slowloris: `BufferedInputStream`, hard wall-clock deadline total per request dengan penyusutan `soTimeout`
 *   dinamis, baca body bertahap 4 KB, tolak `Transfer-Encoding: chunked` & body terpotong.
 * - Pembatas kedalaman JSON (`MAX_JSON_DEPTH = 16`) pencegah `StackOverflowError`, aman terhadap AOSP `org.json`
 *   literal `"null"`, serta batas jumlah item (`MAX_SYNC_ITEMS`) & panjang field.
 */
object HttpBridgeProtocol {

    const val MAX_HEADER_BYTES = 16 * 1024
    const val MAX_BODY_BYTES = 512 * 1024
    const val MAX_SYNC_ITEMS = 64
    const val MAX_SPEAKER_LEN = 80
    const val MAX_INITIALS_LEN = 4
    const val MAX_TEXT_LEN = 2000
    const val MAX_JSON_DEPTH = 16
    const val DEFAULT_REQUEST_DEADLINE_MS = 2000L

    private val SINGLETON_HEADERS = setOf(
        "content-length",
        "host",
        "origin",
        "authorization",
        "content-type"
    )

    private val ALLOWED_ORIGIN_REGEX = Regex(
        "^(chrome-extension://[a-p]{32}|moz-extension://[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|https://([a-z0-9-]+\\.)?zoom\\.us)$",
        RegexOption.IGNORE_CASE
    )

    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun generateSessionToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    fun isAllowedHost(hostHeader: String?, expectedPort: Int): Boolean {
        if (hostHeader.isNullOrBlank()) return false
        val normalized = hostHeader.trim().lowercase(Locale.ROOT)
        return normalized == "127.0.0.1:$expectedPort" || normalized == "localhost:$expectedPort"
    }

    fun isAllowedOrigin(originHeader: String?): Boolean {
        if (originHeader.isNullOrBlank()) return true // Non-browser native loopback clients omit Origin
        return ALLOWED_ORIGIN_REGEX.matches(originHeader.trim())
    }

    fun isValidBearerToken(authHeader: String?, expectedToken: String): Boolean {
        if (expectedToken.isEmpty() || authHeader.isNullOrBlank()) return false
        if (!authHeader.startsWith("Bearer ", ignoreCase = true)) return false
        val provided = authHeader.substring(7).trim()
        if (provided.isEmpty()) return false
        return MessageDigest.isEqual(
            provided.toByteArray(StandardCharsets.UTF_8),
            expectedToken.toByteArray(StandardCharsets.UTF_8)
        )
    }

    fun isJsonContentType(contentTypeHeader: String?): Boolean {
        if (contentTypeHeader.isNullOrBlank()) return false
        val mime = contentTypeHeader.substringBefore(';').trim().lowercase(Locale.ROOT)
        return mime == "application/json"
    }

    fun readHeaders(
        input: BufferedInputStream,
        deadlineNanos: Long,
        onUpdateSocketTimeoutMs: ((Int) -> Unit)? = null
    ): HttpBridgeRequestHead? {
        val headerBytes = readHeaderBlock(input, deadlineNanos, onUpdateSocketTimeoutMs) ?: return null
        val headerText = String(headerBytes, StandardCharsets.ISO_8859_1)
        val lines = headerText.split("\r\n", "\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        if (requestLine.isEmpty()) return null

        val parts = requestLine.split(" ")
        if (parts.size < 2) throw HttpBadRequestException("Request line HTTP tidak valid")
        val method = parts[0].uppercase(Locale.ROOT)
        val path = parts[1].substringBefore("?")

        val headers = linkedMapOf<String, String>()
        for (line in lines.drop(1)) {
            if (line.isBlank()) break
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) throw HttpBadRequestException("Format header HTTP tidak valid")
            val key = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
            val value = line.substring(colonIdx + 1).trim()
            if (key in SINGLETON_HEADERS && headers.containsKey(key)) {
                throw HttpBadRequestException("Duplikat header $key tidak diizinkan")
            }
            headers[key] = value
        }

        if (headers.containsKey("transfer-encoding")) {
            throw HttpUnsupportedTransferException("Transfer-Encoding tidak didukung")
        }

        val rawContentLength = headers["content-length"]
        val contentLength = if (rawContentLength == null) {
            0
        } else {
            val parsed = rawContentLength.toLongOrNull()
                ?: throw HttpBadRequestException("Header Content-Length tidak valid: $rawContentLength")
            if (parsed < 0L) {
                throw HttpBadRequestException("Header Content-Length negatif")
            }
            if (parsed > MAX_BODY_BYTES.toLong()) {
                throw HttpPayloadTooLargeException("Payload melebihi batas maksimum ($MAX_BODY_BYTES byte)")
            }
            parsed.toInt()
        }

        return HttpBridgeRequestHead(
            method = method,
            path = path,
            headers = headers,
            contentLength = contentLength
        )
    }

    fun readBody(
        input: BufferedInputStream,
        contentLength: Int,
        deadlineNanos: Long,
        onUpdateSocketTimeoutMs: ((Int) -> Unit)? = null
    ): String {
        if (contentLength <= 0) return ""
        val bodyBytes = readExactBytesIncremental(input, contentLength, deadlineNanos, onUpdateSocketTimeoutMs)
        return String(bodyBytes, StandardCharsets.UTF_8)
    }

    fun readRequest(
        input: InputStream,
        maxDurationMs: Long = DEFAULT_REQUEST_DEADLINE_MS
    ): HttpBridgeRequest? {
        val buffered = if (input is BufferedInputStream) input else BufferedInputStream(input, 4096)
        val deadlineNanos = System.nanoTime() + maxDurationMs * 1_000_000L
        val head = readHeaders(buffered, deadlineNanos) ?: return null
        val body = readBody(buffered, head.contentLength, deadlineNanos)
        return HttpBridgeRequest(
            method = head.method,
            path = head.path,
            headers = head.headers,
            body = body
        )
    }

    private fun validateJsonNestingDepth(jsonBody: String) {
        var depth = 0
        var inString = false
        var escaped = false
        for (ch in jsonBody) {
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{', '[' -> {
                        depth++
                        if (depth > MAX_JSON_DEPTH) {
                            throw HttpBadRequestException("Kedalaman struktur JSON melebihi batas ($MAX_JSON_DEPTH)")
                        }
                    }
                    '}', ']' -> if (depth > 0) depth--
                }
            }
        }
    }

    private fun JSONObject.optNonNullString(key: String, fallback: String = ""): String {
        if (!has(key) || isNull(key)) return fallback
        return optString(key, fallback)
    }

    fun parseSyncItems(jsonBody: String): List<ParsedCaption> {
        if (jsonBody.isBlank()) return emptyList()
        validateJsonNestingDepth(jsonBody)
        val json = JSONObject(jsonBody)
        val arr = json.optJSONArray("items") ?: return emptyList()
        val parsedList = mutableListOf<ParsedCaption>()
        val limit = minOf(arr.length(), MAX_SYNC_ITEMS)
        for (i in 0 until limit) {
            val obj = arr.optJSONObject(i) ?: continue
            val spk = obj.optNonNullString("speaker", "Pembicara")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
                .ifBlank { "Pembicara" }
                .take(MAX_SPEAKER_LEN)
            val txt = obj.optNonNullString("text", "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
                .take(MAX_TEXT_LEN)
            if (txt.length >= 2 && !CaptionParser.isSelfUiNoise(txt)) {
                val init = obj.optNonNullString("initials", "")
                    .trim()
                    .ifBlank { CaptionParser.getInitials(spk) }
                    .take(MAX_INITIALS_LEN)
                parsedList.add(
                    ParsedCaption(
                        speaker = spk,
                        initials = init,
                        text = txt
                    )
                )
            }
        }
        return parsedList
    }

    fun buildJsonResponse(
        statusCode: Int,
        statusText: String,
        jsonBody: String,
        allowedOrigin: String? = null
    ): ByteArray {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            if (!allowedOrigin.isNullOrBlank() && isAllowedOrigin(allowedOrigin)) {
                val safeOrigin = allowedOrigin.replace("\r", "").replace("\n", "")
                append("Access-Control-Allow-Origin: ").append(safeOrigin).append("\r\n")
                append("Vary: Origin\r\n")
                append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
                append("Access-Control-Allow-Headers: Content-Type, Authorization\r\n")
            }
            append("X-Content-Type-Options: nosniff\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        val headerBytes = header.toByteArray(StandardCharsets.ISO_8859_1)
        return headerBytes + bodyBytes
    }

    private fun remainingMsOrThrow(deadlineNanos: Long): Int {
        val remNanos = deadlineNanos - System.nanoTime()
        if (remNanos <= 0L) {
            throw HttpRequestTimeoutException("Batas waktu pembacaan request terlampaui")
        }
        return ((remNanos + 999_999L) / 1_000_000L).coerceIn(1L, 60_000L).toInt()
    }

    private fun readHeaderBlock(
        input: BufferedInputStream,
        deadlineNanos: Long,
        onUpdateSocketTimeoutMs: ((Int) -> Unit)?
    ): ByteArray? {
        val out = ByteArrayOutputStream(512)
        val tail = ByteArray(4)
        var total = 0
        while (total < MAX_HEADER_BYTES) {
            val remMs = remainingMsOrThrow(deadlineNanos)
            // Perbarui soTimeout periodik atau saat buffer kosong agar klien tidak melampaui 1x deadline
            if (total == 0 || input.available() == 0) {
                onUpdateSocketTimeoutMs?.invoke(remMs)
            }
            val b = input.read()
            if (b == -1) {
                if (total == 0) return null
                throw HttpBadRequestException("Header HTTP tidak lengkap sebelum EOF")
            }
            out.write(b)
            tail[0] = tail[1]
            tail[1] = tail[2]
            tail[2] = tail[3]
            tail[3] = b.toByte()
            total++

            val endsCrLfCrLf = total >= 4 &&
                tail[0] == '\r'.code.toByte() && tail[1] == '\n'.code.toByte() &&
                tail[2] == '\r'.code.toByte() && tail[3] == '\n'.code.toByte()
            val endsLfLf = total >= 2 &&
                tail[2] == '\n'.code.toByte() && tail[3] == '\n'.code.toByte()
            val endsLfCrLf = total >= 3 &&
                tail[1] == '\n'.code.toByte() && tail[2] == '\r'.code.toByte() && tail[3] == '\n'.code.toByte()

            if (endsCrLfCrLf || endsLfLf || endsLfCrLf) {
                return out.toByteArray()
            }
        }
        throw HttpPayloadTooLargeException("Header HTTP melebihi batas maksimum ($MAX_HEADER_BYTES byte)")
    }

    private fun readExactBytesIncremental(
        input: BufferedInputStream,
        length: Int,
        deadlineNanos: Long,
        onUpdateSocketTimeoutMs: ((Int) -> Unit)?
    ): ByteArray {
        val out = ByteArrayOutputStream(minOf(length, 4096))
        val chunk = ByteArray(4096)
        var remaining = length
        while (remaining > 0) {
            val remMs = remainingMsOrThrow(deadlineNanos)
            onUpdateSocketTimeoutMs?.invoke(remMs)
            val toRead = minOf(remaining, chunk.size)
            val read = input.read(chunk, 0, toRead)
            if (read == -1) {
                throw HttpBadRequestException("Body HTTP terpotong sebelum mencapai Content-Length ($length byte)")
            }
            out.write(chunk, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }
}
