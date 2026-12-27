package id.zoomtranscriber.huawei

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LocalBridgeSecurityTrialTest {

    private data class RawHttpResponse(
        val statusLine: String,
        val statusCode: Int,
        val headers: Map<String, String>,
        val rawHeaders: String,
        val body: String
    )

    private fun readHttpResponse(socket: Socket): RawHttpResponse {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        val input = socket.getInputStream()
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            out.write(buf, 0, n)
        }
        val full = out.toByteArray()
        val text = String(full, StandardCharsets.UTF_8)
        val sepIdx = text.indexOf("\r\n\r\n")
        val headerBlock = if (sepIdx >= 0) text.substring(0, sepIdx) else text
        val body = if (sepIdx >= 0) text.substring(sepIdx + 4) else ""

        val lines = headerBlock.split("\r\n")
        val statusLine = lines.firstOrNull().orEmpty()
        val statusCode = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: -1
        val headers = linkedMapOf<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                    line.substring(colon + 1).trim()
            }
        }
        return RawHttpResponse(
            statusLine = statusLine,
            statusCode = statusCode,
            headers = headers,
            rawHeaders = headerBlock,
            body = body
        )
    }

    private fun sendRawHttp(
        port: Int,
        rawBytes: ByteArray,
        halfCloseOutput: Boolean = false,
        readTimeoutMs: Int = 3000
    ): RawHttpResponse {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 2000)
            socket.soTimeout = readTimeoutMs
            val out = socket.getOutputStream()
            out.write(rawBytes)
            out.flush()
            if (halfCloseOutput) {
                socket.shutdownOutput()
            }
            return readHttpResponse(socket)
        }
    }

    private fun buildPostSyncRequest(
        host: String?,
        origin: String?,
        contentType: String?,
        authorization: String?,
        jsonBody: String,
        extraHeaders: List<String> = emptyList()
    ): ByteArray {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val headerStr = buildString {
            append("POST /sync HTTP/1.1\r\n")
            if (host != null) append("Host: ").append(host).append("\r\n")
            if (origin != null) append("Origin: ").append(origin).append("\r\n")
            if (contentType != null) append("Content-Type: ").append(contentType).append("\r\n")
            if (authorization != null) append("Authorization: ").append(authorization).append("\r\n")
            for (h in extraHeaders) append(h).append("\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("\r\n")
        }
        return headerStr.toByteArray(StandardCharsets.ISO_8859_1) + bodyBytes
    }

    @Test
    fun validHealthOptionsAndSyncRequests_enforceStrictOriginEchoAndIngestExactItems() {
        val token = "trial-session-token-0123456789abcdef0123456789ab"
        val received = CopyOnWriteArrayList<ParsedCaption>()
        val server = LocalBridgeHttpServer(
            requestedPort = 0,
            authToken = token,
            onSyncItems = { items -> received.addAll(items) }
        )
        assertTrue("Server must start on ephemeral port", server.start())
        try {
            val port = server.boundPort
            assertTrue("Expected bound ephemeral port > 0", port > 0)
            assertTrue(server.isRunning())

            // 1. Valid GET /health without Origin (native loopback client)
            val healthReq = (
                "GET /health HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val healthResp = sendRawHttp(port, healthReq)
            assertEquals(200, healthResp.statusCode)
            assertTrue(healthResp.body.contains("\"status\":\"ok\""))
            assertEquals("nosniff", healthResp.headers["x-content-type-options"])
            assertFalse("Non-origin request should not emit ACAO", healthResp.headers.containsKey("access-control-allow-origin"))
            assertFalse(healthResp.rawHeaders.contains("Access-Control-Allow-Origin: *"))
            assertFalse(healthResp.rawHeaders.contains("Access-Control-Allow-Private-Network"))

            // 2. Valid OPTIONS preflight from Zoom Web
            val optionsReq = (
                "OPTIONS /sync HTTP/1.1\r\n" +
                    "Host: localhost:$port\r\n" +
                    "Origin: https://us05web.zoom.us\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val optionsResp = sendRawHttp(port, optionsReq)
            assertEquals(200, optionsResp.statusCode)
            assertEquals("https://us05web.zoom.us", optionsResp.headers["access-control-allow-origin"])
            assertEquals("Origin", optionsResp.headers["vary"])
            assertFalse(optionsResp.rawHeaders.contains("Access-Control-Allow-Origin: *"))
            assertFalse(optionsResp.rawHeaders.contains("Access-Control-Allow-Private-Network"))

            // 3. Valid POST /sync with Zoom origin, JSON Content-Type, and valid Bearer token
            val body = """{"items":[{"speaker":"Fairuz Zahran","text":"Selamat pagi — café ✅"},{"speaker":"Dr. Budi Santoso","text":"Agenda rapat dimulai sekarang."}]}"""
            val syncReq = buildPostSyncRequest(
                host = "127.0.0.1:$port",
                origin = "https://us05web.zoom.us",
                contentType = "application/json; charset=utf-8",
                authorization = "Bearer $token",
                jsonBody = body
            )
            val syncResp = sendRawHttp(port, syncReq)
            assertEquals(200, syncResp.statusCode)
            assertEquals("""{"status":"ok","ingested":2}""", syncResp.body)
            assertEquals("https://us05web.zoom.us", syncResp.headers["access-control-allow-origin"])
            assertEquals("Origin", syncResp.headers["vary"])
            assertFalse("Wildcard CORS must NEVER be returned", syncResp.rawHeaders.contains("Access-Control-Allow-Origin: *"))
            assertFalse("Private-Network CORS must NEVER be returned", syncResp.rawHeaders.contains("Access-Control-Allow-Private-Network"))

            assertEquals(2, received.size)
            assertEquals("Fairuz Zahran", received[0].speaker)
            assertEquals("FZ", received[0].initials)
            assertEquals("Selamat pagi — café ✅", received[0].text)
            assertEquals("Dr. Budi Santoso", received[1].speaker)
            assertEquals("BS", received[1].initials)
            assertEquals("Agenda rapat dimulai sekarang.", received[1].text)

            // 4. Unknown path -> 404 Not Found
            val notFoundReq = (
                "GET /does-not-exist HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val notFoundResp = sendRawHttp(port, notFoundReq)
            assertEquals(404, notFoundResp.statusCode)
        } finally {
            server.stop()
        }
        assertFalse(server.isRunning())
        assertEquals(-1, server.boundPort)
    }

    @Test
    fun securityRejections_dnsRebindingCsrfUnauthorizedAndUnsupportedMediaType() {
        val token = "strict-auth-token-99887766554433221100aabbccddeeff"
        val received = CopyOnWriteArrayList<ParsedCaption>()
        val server = LocalBridgeHttpServer(
            requestedPort = 0,
            authToken = token,
            onSyncItems = { items -> received.addAll(items) }
        )
        assertTrue(server.start())
        try {
            val port = server.boundPort
            val validBody = """{"items":[{"speaker":"Attacker","text":"Should never be ingested"}]}"""

            // 1. DNS Rebinding: Host: attacker.com:<port> -> 403
            val rebindResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "attacker.com:$port",
                    origin = "https://us05web.zoom.us",
                    contentType = "application/json",
                    authorization = "Bearer $token",
                    jsonBody = validBody
                )
            )
            assertEquals(403, rebindResp.statusCode)
            assertTrue(rebindResp.body.contains("invalid_host"))
            assertFalse(rebindResp.headers.containsKey("access-control-allow-origin"))

            // 2. Drive-by CSRF: Origin: https://evil.example -> 403 (and no ACAO header)
            val csrfResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = "https://evil.example",
                    contentType = "application/json",
                    authorization = "Bearer $token",
                    jsonBody = validBody
                )
            )
            assertEquals(403, csrfResp.statusCode)
            assertTrue(csrfResp.body.contains("invalid_origin"))
            assertFalse(csrfResp.headers.containsKey("access-control-allow-origin"))

            // Subdomain spoof & insecure http scheme -> 403
            val spoofOriginResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = "https://zoom.us.evil.example",
                    contentType = "application/json",
                    authorization = "Bearer $token",
                    jsonBody = validBody
                )
            )
            assertEquals(403, spoofOriginResp.statusCode)

            val httpOriginResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = "http://us05web.zoom.us",
                    contentType = "application/json",
                    authorization = "Bearer $token",
                    jsonBody = validBody
                )
            )
            assertEquals(403, httpOriginResp.statusCode)

            // 3. Missing Bearer token -> 401
            val missingAuthResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = "https://us05web.zoom.us",
                    contentType = "application/json",
                    authorization = null,
                    jsonBody = validBody
                )
            )
            assertEquals(401, missingAuthResp.statusCode)
            assertTrue(missingAuthResp.body.contains("unauthorized"))

            // 4. Wrong Bearer token -> 401
            val wrongAuthResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = "https://us05web.zoom.us",
                    contentType = "application/json",
                    authorization = "Bearer wrong-token-value",
                    jsonBody = validBody
                )
            )
            assertEquals(401, wrongAuthResp.statusCode)
            assertTrue(wrongAuthResp.body.contains("unauthorized"))

            // 5. Wrong Content-Type: text/plain -> 415
            val textPlainResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = "https://us05web.zoom.us",
                    contentType = "text/plain",
                    authorization = "Bearer $token",
                    jsonBody = validBody
                )
            )
            assertEquals(415, textPlainResp.statusCode)
            assertTrue(textPlainResp.body.contains("json_content_type_required"))

            assertTrue("Zero items may be ingested by rejected requests", received.isEmpty())
        } finally {
            server.stop()
        }
    }

    @Test
    fun protocolAbuseRejections_chunkedDuplicateOversizedTruncatedEofAndInvalidJson() {
        val token = "protocol-abuse-token-abcdef0123456789"
        val received = CopyOnWriteArrayList<ParsedCaption>()
        val server = LocalBridgeHttpServer(
            requestedPort = 0,
            authToken = token,
            onSyncItems = { items -> received.addAll(items) }
        )
        assertTrue(server.start())
        try {
            val port = server.boundPort

            // 1. Transfer-Encoding: chunked -> 501
            val chunkedReq = (
                "POST /sync HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Authorization: Bearer $token\r\n" +
                    "Transfer-Encoding: chunked\r\n\r\n" +
                    "5\r\nhello\r\n0\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val chunkedResp = sendRawHttp(port, chunkedReq)
            assertEquals(501, chunkedResp.statusCode)
            assertTrue(chunkedResp.body.contains("transfer_encoding_not_supported"))

            // 2. Duplicate Content-Length -> 400 (HTTP request smuggling protection)
            val dupClReq = (
                "POST /sync HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Authorization: Bearer $token\r\n" +
                    "Content-Length: 10\r\n" +
                    "Content-Length: 10\r\n\r\n" +
                    "0123456789"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val dupClResp = sendRawHttp(port, dupClReq)
            assertEquals(400, dupClResp.statusCode)
            assertTrue(dupClResp.body.contains("bad_request"))

            // 3. Oversized Content-Length (> 512 KB) -> 413
            val oversizedReq = (
                "POST /sync HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Authorization: Bearer $token\r\n" +
                    "Content-Length: ${HttpBridgeProtocol.MAX_BODY_BYTES + 1}\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val oversizedResp = sendRawHttp(port, oversizedReq)
            assertEquals(413, oversizedResp.statusCode)
            assertTrue(oversizedResp.body.contains("payload_too_large"))

            // 4. Truncated EOF body (declares 120 bytes, sends only 12 bytes and half-closes output) -> 400
            val truncatedReq = (
                "POST /sync HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Authorization: Bearer $token\r\n" +
                    "Content-Length: 120\r\n\r\n" +
                    "{\"items\":[{"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val truncatedResp = sendRawHttp(port, truncatedReq, halfCloseOutput = true)
            assertEquals(400, truncatedResp.statusCode)
            assertTrue(truncatedResp.body.contains("bad_request"))

            // 5. Malformed JSON -> 400 invalid_json
            val badJsonResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = null,
                    contentType = "application/json",
                    authorization = "Bearer $token",
                    jsonBody = "{not-valid-json"
                )
            )
            assertEquals(400, badJsonResp.statusCode)
            assertTrue(badJsonResp.body.contains("invalid_json"))

            assertTrue(received.isEmpty())
        } finally {
            server.stop()
        }
    }

    @Test
    fun slowlorisDelayedRequest_hitsShortRequestDeadlineWith408AndServerRecovers() {
        val server = LocalBridgeHttpServer(
            requestedPort = 0,
            authToken = "slowloris-trial-token",
            requestDeadlineMs = 250L,
            onSyncItems = {}
        )
        assertTrue(server.start())
        try {
            val port = server.boundPort
            val partialRequest = "POST /sync HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nContent-Type: application/json\r\n"
                .toByteArray(StandardCharsets.ISO_8859_1)

            // Drip 1 byte every 50ms (each read < 500ms soTimeout, total > 250ms requestDeadlineMs)
            val resp = Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 2000)
                socket.soTimeout = 3000
                val out = socket.getOutputStream()
                try {
                    for (i in 0 until minOf(partialRequest.size, 15)) {
                        out.write(partialRequest[i].toInt())
                        out.flush()
                        Thread.sleep(50L)
                    }
                } catch (_: IOException) {
                    // Server may close socket right after writing 408 response
                }
                readHttpResponse(socket)
            }

            assertEquals("Slowloris drip must be rejected with 408 Request Timeout", 408, resp.statusCode)
            assertTrue(resp.body.contains("request_timeout"))

            // 2. Silent-stall Slowloris (partial headers then total silence) must also return 408 Request Timeout
            val silentResp = Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 2000)
                socket.soTimeout = 3000
                socket.getOutputStream().write("POST /sync HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                socket.getOutputStream().flush()
                readHttpResponse(socket)
            }
            assertEquals("Silent-stall Slowloris must return 408 Request Timeout", 408, silentResp.statusCode)
            assertTrue(silentResp.body.contains("request_timeout"))

            // 3. Deeply nested JSON (>16 levels) must be rejected with 400 (no StackOverflowError)
            val deepJson = "[".repeat(30) + "1" + "]".repeat(30)
            val deepResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = "https://us05web.zoom.us",
                    contentType = "application/json",
                    authorization = "Bearer slowloris-trial-token",
                    jsonBody = deepJson
                )
            )
            assertEquals("Deeply nested JSON must return 400 Bad Request", 400, deepResp.statusCode)

            // 4. Duplicate Host header must be rejected with 400 Bad Request
            val dupHostReq = (
                "GET /health HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Host: evil.example\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val dupHostResp = sendRawHttp(port, dupHostReq)
            assertEquals("Duplicate Host header must return 400", 400, dupHostResp.statusCode)

            // Verify server remains healthy for subsequent legitimate requests
            val healthReq = (
                "GET /health HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val healthResp = sendRawHttp(port, healthReq)
            assertEquals(200, healthResp.statusCode)
        } finally {
            server.stop()
        }
    }

    @Test
    fun aospJsonNullSafety_andMaxSyncItems64CapEnforcedOverLiveSocket() {
        val token = "json-cap-trial-token-123456"
        val received = CopyOnWriteArrayList<ParsedCaption>()
        val server = LocalBridgeHttpServer(
            requestedPort = 0,
            authToken = token,
            onSyncItems = { items -> received.addAll(items) }
        )
        assertTrue(server.start())
        try {
            val port = server.boundPort

            // 1. AOSP JSON null handling: {"speaker":null,"text":null} must be ignored (NEVER literal "null")
            val nullPayload = """
                {
                  "items": [
                    {"speaker": null, "text": null},
                    {"speaker": "Fairuz", "text": null},
                    {"speaker": null, "initials": null, "text": "Teks valid tanpa nama pembicara"},
                    {"speaker": "Budi Santoso", "initials": null, "text": "Teks valid tanpa inisial"}
                  ]
                }
            """.trimIndent()
            val nullResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = "https://us05web.zoom.us",
                    contentType = "application/json",
                    authorization = "Bearer $token",
                    jsonBody = nullPayload
                )
            )
            assertEquals(200, nullResp.statusCode)
            assertEquals("""{"status":"ok","ingested":2}""", nullResp.body)
            assertEquals(2, received.size)
            assertEquals("Pembicara", received[0].speaker)
            assertEquals("PE", received[0].initials)
            assertEquals("Teks valid tanpa nama pembicara", received[0].text)
            assertEquals("Budi Santoso", received[1].speaker)
            assertEquals("BS", received[1].initials)
            assertEquals("Teks valid tanpa inisial", received[1].text)
            assertTrue(
                "No field may ever contain literal string 'null'",
                received.none { it.speaker.equals("null", ignoreCase = true) || it.initials.equals("null", ignoreCase = true) || it.text.equals("null", ignoreCase = true) }
            )

            // 2. MAX_SYNC_ITEMS = 64 cap enforced against 100-item batch
            received.clear()
            val itemsArr = JSONArray()
            for (i in 0 until 100) {
                itemsArr.put(
                    JSONObject().apply {
                        put("speaker", "Pembicara $i")
                        put("text", "Kalimat uji batas maksimum nomor $i")
                    }
                )
            }
            val batchPayload = JSONObject().put("items", itemsArr).toString()
            val capResp = sendRawHttp(
                port,
                buildPostSyncRequest(
                    host = "127.0.0.1:$port",
                    origin = "https://us05web.zoom.us",
                    contentType = "application/json",
                    authorization = "Bearer $token",
                    jsonBody = batchPayload
                )
            )
            assertEquals(200, capResp.statusCode)
            assertEquals("""{"status":"ok","ingested":${HttpBridgeProtocol.MAX_SYNC_ITEMS}}""", capResp.body)
            assertEquals(HttpBridgeProtocol.MAX_SYNC_ITEMS, received.size)
            assertEquals("Kalimat uji batas maksimum nomor 0", received.first().text)
            assertEquals("Kalimat uji batas maksimum nomor 63", received.last().text)
        } finally {
            server.stop()
        }
    }

    @Test
    fun concurrent8ClientBurstTrial_zeroLostValidSyncItemsAndCleanShutdown() {
        val token = "concurrent-burst-token-778899"
        val received = CopyOnWriteArrayList<ParsedCaption>()
        val server = LocalBridgeHttpServer(
            requestedPort = 0,
            authToken = token,
            onSyncItems = { items -> received.addAll(items) }
        )
        assertTrue(server.start())
        val port = server.boundPort
        val clientCount = 8
        val itemsPerClient = 4
        val pool = Executors.newFixedThreadPool(clientCount)

        try {
            val readyGate = CountDownLatch(clientCount)
            val fireGate = CountDownLatch(1)
            val doneGate = CountDownLatch(clientCount)
            val okResponses = AtomicInteger(0)
            val errors = CopyOnWriteArrayList<Throwable>()

            for (clientId in 0 until clientCount) {
                pool.execute {
                    try {
                        val arr = JSONArray()
                        for (k in 0 until itemsPerClient) {
                            arr.put(
                                JSONObject().apply {
                                    put("speaker", "Speaker $clientId")
                                    put("text", "Burst client=$clientId seq=$k payload valid")
                                }
                            )
                        }
                        val reqBytes = buildPostSyncRequest(
                            host = "127.0.0.1:$port",
                            origin = "https://us05web.zoom.us",
                            contentType = "application/json",
                            authorization = "Bearer $token",
                            jsonBody = JSONObject().put("items", arr).toString()
                        )
                        readyGate.countDown()
                        assertTrue(fireGate.await(5, TimeUnit.SECONDS))

                        val resp = sendRawHttp(port, reqBytes, readTimeoutMs = 5000)
                        if (resp.statusCode == 200 && resp.body == """{"status":"ok","ingested":$itemsPerClient}""") {
                            okResponses.incrementAndGet()
                        } else {
                            errors.add(AssertionError("Client $clientId unexpected response: ${resp.statusCode} ${resp.body}"))
                        }
                    } catch (t: Throwable) {
                        errors.add(t)
                    } finally {
                        doneGate.countDown()
                    }
                }
            }

            assertTrue("All 8 client workers must reach start gate", readyGate.await(5, TimeUnit.SECONDS))
            fireGate.countDown()
            assertTrue("All 8 concurrent clients must finish within 10s", doneGate.await(10, TimeUnit.SECONDS))

            assertTrue("Unexpected client errors: $errors", errors.isEmpty())
            assertEquals("All 8 concurrent clients must get HTTP 200", clientCount, okResponses.get())

            val expectedTexts = (0 until clientCount).flatMap { c ->
                (0 until itemsPerClient).map { k -> "Burst client=$c seq=$k payload valid" }
            }.toSet()
            assertEquals("Zero valid sync items may be lost", expectedTexts.size, received.size)
            assertEquals(expectedTexts, received.map { it.text }.toSet())
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(3, TimeUnit.SECONDS)
            server.stop()
        }

        // Confirm clean shutdown: socket is closed and port no longer accepts connections
        assertFalse(server.isRunning())
        assertEquals(-1, server.boundPort)
        var connectFailed = false
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", port), 500)
            }
        } catch (_: IOException) {
            connectFailed = true
        }
        assertTrue("Closed server port $port must reject new connections", connectFailed)
    }
}
