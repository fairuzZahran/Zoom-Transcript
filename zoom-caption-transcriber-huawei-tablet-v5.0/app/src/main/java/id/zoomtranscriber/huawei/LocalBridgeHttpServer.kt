package id.zoomtranscriber.huawei

import org.json.JSONException
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Server HTTP loopback murni JVM (`127.0.0.1`) untuk ekstensi Zoom Web Tablet.
 * - Mendukung `port = 0` (ephemeral port) untuk pengujian live socket di JUnit.
 * - Thread pool terbatas (`ArrayBlockingQueue(8)` + `AbortPolicy`) agar aman terhadap FD exhaustion / Slowloris.
 * - Memvalidasi ketat `Host`, `Origin`, `Content-Type: application/json`, dan Bearer token **sebelum** membaca body.
 * - Menangani `SocketTimeoutException` → `408 Request Timeout` dengan penyusutan `soTimeout` dinamis.
 */
class LocalBridgeHttpServer(
    private val requestedPort: Int = DEFAULT_PORT,
    val authToken: String = HttpBridgeProtocol.generateSessionToken(),
    private val requestDeadlineMs: Long = HttpBridgeProtocol.DEFAULT_REQUEST_DEADLINE_MS,
    private val onSyncItems: (List<ParsedCaption>) -> Unit,
    private val onRunningChanged: (Boolean) -> Unit = {}
) {
    companion object {
        const val DEFAULT_PORT = 18765
    }

    private val running = AtomicBoolean(false)

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    var boundPort: Int = -1
        private set

    private var executor: ThreadPoolExecutor? = null
    private var acceptThread: Thread? = null

    fun isRunning(): Boolean = running.get()

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        return try {
            val server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), requestedPort), 16)
            }
            serverSocket = server
            boundPort = server.localPort

            val pool = ThreadPoolExecutor(
                2,
                4,
                30L,
                TimeUnit.SECONDS,
                ArrayBlockingQueue(8),
                { r -> Thread(r, "BridgeClientWorker").apply { isDaemon = true } },
                ThreadPoolExecutor.AbortPolicy()
            )
            executor = pool
            onRunningChanged(true)

            val thread = Thread({
                try {
                    while (!server.isClosed && running.get()) {
                        val client = server.accept()
                        try {
                            pool.execute { handleClient(client, boundPort) }
                        } catch (_: RejectedExecutionException) {
                            try {
                                val busy = HttpBridgeProtocol.buildJsonResponse(
                                    503,
                                    "Service Unavailable",
                                    "{\"error\":\"server_busy\"}"
                                )
                                client.getOutputStream().write(busy)
                                client.getOutputStream().flush()
                            } catch (_: Exception) {}
                            try { client.close() } catch (_: Exception) {}
                        }
                    }
                } catch (_: Exception) {
                    // Normal saat server.close() dipanggil dari stop()
                } finally {
                    running.set(false)
                    onRunningChanged(false)
                }
            }, "ZoomBrowserBridge").apply { isDaemon = true }
            acceptThread = thread
            thread.start()
            true
        } catch (_: Exception) {
            running.set(false)
            boundPort = -1
            onRunningChanged(false)
            false
        }
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        boundPort = -1
        val thread = acceptThread
        acceptThread = null
        try { thread?.join(500) } catch (_: InterruptedException) {}
        executor?.shutdownNow()
        executor = null
        onRunningChanged(false)
    }

    private fun handleClient(client: Socket, activePort: Int) {
        try {
            val deadlineNanos = System.nanoTime() + requestDeadlineMs * 1_000_000L
            val updateTimeout: (Int) -> Unit = { remMs ->
                try { client.soTimeout = remMs.coerceAtLeast(1) } catch (_: Exception) {}
            }
            updateTimeout(requestDeadlineMs.toInt().coerceAtLeast(1))

            val buffered = BufferedInputStream(client.getInputStream(), 4096)
            val head = HttpBridgeProtocol.readHeaders(buffered, deadlineNanos, updateTimeout)
            val responseBytes = routeAndReadBody(head, buffered, activePort, deadlineNanos, updateTimeout)
            client.getOutputStream().write(responseBytes)
            client.getOutputStream().flush()
        } catch (_: HttpPayloadTooLargeException) {
            writeErrorSafe(client, 413, "Payload Too Large", "payload_too_large")
        } catch (_: HttpUnsupportedTransferException) {
            writeErrorSafe(client, 501, "Not Implemented", "transfer_encoding_not_supported")
        } catch (_: HttpRequestTimeoutException) {
            writeErrorSafe(client, 408, "Request Timeout", "request_timeout")
        } catch (_: SocketTimeoutException) {
            writeErrorSafe(client, 408, "Request Timeout", "request_timeout")
        } catch (_: HttpBadRequestException) {
            writeErrorSafe(client, 400, "Bad Request", "bad_request")
        } catch (_: JSONException) {
            writeErrorSafe(client, 400, "Bad Request", "invalid_json")
        } catch (_: Exception) {
            writeErrorSafe(client, 400, "Bad Request", "bad_request")
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun routeAndReadBody(
        head: HttpBridgeRequestHead?,
        buffered: BufferedInputStream,
        activePort: Int,
        deadlineNanos: Long,
        updateTimeout: (Int) -> Unit
    ): ByteArray {
        if (head == null) {
            return HttpBridgeProtocol.buildJsonResponse(400, "Bad Request", "{\"error\":\"empty_request\"}")
        }

        // 1. Tolak DNS Rebinding SEBELUM membaca body
        val host = head.headers["host"]
        if (!HttpBridgeProtocol.isAllowedHost(host, activePort)) {
            return HttpBridgeProtocol.buildJsonResponse(403, "Forbidden", "{\"error\":\"invalid_host\"}")
        }

        // 2. Tolak Drive-By CSRF lintas situs SEBELUM membaca body
        val origin = head.headers["origin"]
        if (!HttpBridgeProtocol.isAllowedOrigin(origin)) {
            return HttpBridgeProtocol.buildJsonResponse(403, "Forbidden", "{\"error\":\"invalid_origin\"}")
        }

        if (head.method == "OPTIONS") {
            return HttpBridgeProtocol.buildJsonResponse(200, "OK", "{\"status\":\"ok\"}", allowedOrigin = origin)
        }

        if (head.method == "GET" && head.path == "/health") {
            return HttpBridgeProtocol.buildJsonResponse(
                200,
                "OK",
                "{\"status\":\"ok\"}",
                allowedOrigin = origin
            )
        }

        if (head.method == "POST" && head.path == "/sync") {
            // 3. Validasi Content-Type & Bearer token SEBELUM mengalokasi / membaca body (anti-DoS)
            if (!HttpBridgeProtocol.isJsonContentType(head.headers["content-type"])) {
                return HttpBridgeProtocol.buildJsonResponse(
                    415,
                    "Unsupported Media Type",
                    "{\"error\":\"json_content_type_required\"}",
                    allowedOrigin = origin
                )
            }
            if (!HttpBridgeProtocol.isValidBearerToken(head.headers["authorization"], authToken)) {
                return HttpBridgeProtocol.buildJsonResponse(
                    401,
                    "Unauthorized",
                    "{\"error\":\"unauthorized\"}",
                    allowedOrigin = origin
                )
            }

            val body = HttpBridgeProtocol.readBody(buffered, head.contentLength, deadlineNanos, updateTimeout)
            val parsedList = HttpBridgeProtocol.parseSyncItems(body)
            if (parsedList.isNotEmpty()) {
                onSyncItems(parsedList)
            }
            return HttpBridgeProtocol.buildJsonResponse(
                200,
                "OK",
                "{\"status\":\"ok\",\"ingested\":${parsedList.size}}",
                allowedOrigin = origin
            )
        }

        return HttpBridgeProtocol.buildJsonResponse(404, "Not Found", "{\"error\":\"not_found\"}", allowedOrigin = origin)
    }

    private fun writeErrorSafe(client: Socket, code: Int, status: String, errKey: String) {
        try {
            val bytes = HttpBridgeProtocol.buildJsonResponse(code, status, "{\"error\":\"$errKey\"}")
            client.getOutputStream().write(bytes)
            client.getOutputStream().flush()
        } catch (_: Exception) {}
    }
}
