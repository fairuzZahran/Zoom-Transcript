package id.zoomtranscriber.huawei

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

data class HttpBridgeRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String
)

/**
 * Parser & formatter HTTP/1.1 berbasis byte untuk Local Browser Bridge (127.0.0.1:18765).
 * Menangani Content-Length dalam byte (aman untuk UTF-8 multi-byte / emoji),
 * memvalidasi header Content-Length, membatasi ukuran header & payload agar aman dari DoS/OOM,
 * serta menyertakan header CORS & Private Network Access.
 */
object HttpBridgeProtocol {

    const val MAX_HEADER_BYTES = 16 * 1024
    const val MAX_BODY_BYTES = 512 * 1024

    fun readRequest(input: InputStream): HttpBridgeRequest? {
        val headerBytes = readHeaderBlock(input) ?: return null
        val headerText = String(headerBytes, StandardCharsets.ISO_8859_1)
        val lines = headerText.split("\r\n", "\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        if (requestLine.isEmpty()) return null

        val parts = requestLine.split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.ROOT)
        val path = parts[1].substringBefore("?")

        val headers = linkedMapOf<String, String>()
        for (line in lines.drop(1)) {
            if (line.isBlank()) break
            val colonIdx = line.indexOf(':')
            if (colonIdx > 0) {
                val key = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
                val value = line.substring(colonIdx + 1).trim()
                headers[key] = value
            }
        }

        val rawContentLength = headers["content-length"]
        val contentLength = if (rawContentLength == null) {
            0
        } else {
            val parsed = rawContentLength.toLongOrNull()
                ?: throw IllegalArgumentException("Header Content-Length tidak valid: $rawContentLength")
            if (parsed < 0L || parsed > MAX_BODY_BYTES.toLong()) {
                throw IllegalArgumentException("Payload melebihi batas maksimum ($MAX_BODY_BYTES byte)")
            }
            parsed.toInt()
        }

        val body = if (contentLength > 0) {
            val bodyBytes = readExactBytes(input, contentLength)
            String(bodyBytes, StandardCharsets.UTF_8)
        } else {
            ""
        }

        return HttpBridgeRequest(
            method = method,
            path = path,
            headers = headers,
            body = body
        )
    }

    fun parseSyncItems(jsonBody: String): List<ParsedCaption> {
        if (jsonBody.isBlank()) return emptyList()
        val json = JSONObject(jsonBody)
        val arr = json.optJSONArray("items") ?: return emptyList()
        val parsedList = mutableListOf<ParsedCaption>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val spk = obj.optString("speaker", "Pembicara").trim().ifBlank { "Pembicara" }
            val txt = obj.optString("text", "").trim()
            if (txt.length >= 2) {
                val init = obj.optString("initials", "").trim().ifBlank { CaptionParser.getInitials(spk) }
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

    fun buildJsonResponse(statusCode: Int, statusText: String, jsonBody: String): ByteArray {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Access-Control-Allow-Private-Network: true\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        val headerBytes = header.toByteArray(StandardCharsets.ISO_8859_1)
        return headerBytes + bodyBytes
    }

    private fun readHeaderBlock(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var state = 0 // detects \r\n\r\n or \n\n
        var prevByte = -1
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toByteArray()
            }
            out.write(b)
            if (b == '\n'.code) {
                if (prevByte == '\n'.code || state == 3) {
                    return out.toByteArray()
                }
                state = if (prevByte == '\r'.code) 2 else 1
            } else if (b == '\r'.code && state == 2) {
                state = 3
            } else {
                state = 0
            }
            prevByte = b
        }
        throw IllegalArgumentException("Header HTTP melebihi batas maksimum ($MAX_HEADER_BYTES byte)")
    }

    private fun readExactBytes(input: InputStream, length: Int): ByteArray {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read == -1) break
            offset += read
        }
        return if (offset == length) buffer else buffer.copyOf(offset)
    }
}
