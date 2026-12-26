package id.zoomtranscriber.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class HttpBridgeProtocolTest {

    @Test
    fun readRequest_handlesMultiByteUtf8ContentLengthAccurately() {
        val jsonBody = """{"items":[{"speaker":"Fairuz 🎙️","text":"Halo — café & résumé ✅"}]}"""
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        // Pastikan panjang byte lebih besar dari jumlah karakter (menguji bug lama CharArray)
        assertTrue(bodyBytes.size > jsonBody.length)

        val rawHttp = buildString {
            append("POST /sync HTTP/1.1\r\n")
            append("Host: 127.0.0.1:18765\r\n")
            append("Content-Type: application/json\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("\r\n")
        }.toByteArray(StandardCharsets.ISO_8859_1) + bodyBytes

        val req = HttpBridgeProtocol.readRequest(ByteArrayInputStream(rawHttp))
        assertNotNull(req)
        assertEquals("POST", req!!.method)
        assertEquals("/sync", req.path)
        assertEquals(jsonBody, req.body)

        val items = HttpBridgeProtocol.parseSyncItems(req.body)
        assertEquals(1, items.size)
        assertEquals("Fairuz 🎙️", items[0].speaker)
        assertEquals("FA", items[0].initials)
        assertEquals("Halo — café & résumé ✅", items[0].text)
    }

    @Test(expected = IllegalArgumentException::class)
    fun readRequest_rejectsOversizedPayload() {
        val rawHttp = (
            "POST /sync HTTP/1.1\r\n" +
                "Content-Length: ${HttpBridgeProtocol.MAX_BODY_BYTES + 1}\r\n\r\n"
            ).toByteArray(StandardCharsets.ISO_8859_1)
        HttpBridgeProtocol.readRequest(ByteArrayInputStream(rawHttp))
    }

    @Test(expected = IllegalArgumentException::class)
    fun readRequest_rejectsMalformedContentLength() {
        val rawHttp = (
            "POST /sync HTTP/1.1\r\n" +
                "Content-Length: not-a-number\r\n\r\n"
            ).toByteArray(StandardCharsets.ISO_8859_1)
        HttpBridgeProtocol.readRequest(ByteArrayInputStream(rawHttp))
    }

    @Test
    fun buildJsonResponse_includesCorsPrivateNetworkAndAccurateContentLength() {
        val body = """{"status":"ok","msg":"✓"}"""
        val responseStr = String(
            HttpBridgeProtocol.buildJsonResponse(200, "OK", body),
            StandardCharsets.UTF_8
        )
        assertTrue(responseStr.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(responseStr.contains("Access-Control-Allow-Private-Network: true\r\n"))
        assertTrue(responseStr.contains("Content-Length: ${body.toByteArray(StandardCharsets.UTF_8).size}\r\n"))
        assertTrue(responseStr.endsWith(body))
    }
}
