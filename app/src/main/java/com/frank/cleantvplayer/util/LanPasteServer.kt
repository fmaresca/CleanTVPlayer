package com.frank.cleantvplayer.util

import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hardened zero-dependency local-LAN HTTP paste server (Phase 4).
 * - Binds strictly to the advertised site-local IPv4 interface (never 0.0.0.0).
 * - Caps header count (<= 32 lines), header bytes (<= 8 KiB), body bytes (<= 8 KiB),
 *   and total connection duration (10s deadline).
 * - Parses `t=` strictly as a query parameter with constant-time MessageDigest.isEqual()
 *   and closes automatically after 10 failed token attempts or 1 successful POST.
 */
class LanPasteServer(
    private val fieldLabel: String = "Playlist URL or Credential",
    private val onSubmitted: (String) -> Unit
) : Closeable {
    companion object {
        private const val MAX_HEADER_LINES = 32
        private const val MAX_HEADER_BYTES = 8192
        private const val MAX_BODY_BYTES = 8192
        private const val MAX_FAILED_ATTEMPTS = 10
        private const val CONN_DEADLINE_MS = 10_000L
    }

    private val token: String = ByteArray(12).let { b ->
        SecureRandom().nextBytes(b)
        b.joinToString("") { "%02x".format(it) }
    }
    private val tokenBytes: ByteArray = token.toByteArray(Charsets.UTF_8)
    private val failedAttempts = AtomicInteger(0)
    private val closed = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()
    private var serverSocket: ServerSocket? = null

    fun start(): String? {
        val bindAddr = findLocalIpv4Address() ?: return null
        val ip = bindAddr.hostAddress ?: return null
        return try {
            // Bind strictly to the advertised site-local IPv4 address (never 0.0.0.0)
            val ss = ServerSocket(0, 8, bindAddr)
            serverSocket = ss
            val port = ss.localPort
            executor.execute { serveLoop(ss) }
            "http://$ip:$port/?t=$token"
        } catch (_: Exception) {
            close()
            null
        }
    }

    private fun extractQueryToken(requestTarget: String): String? {
        val qIdx = requestTarget.indexOf('?')
        if (qIdx < 0 || qIdx + 1 >= requestTarget.length) return null
        val query = requestTarget.substring(qIdx + 1)
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq == 1 && pair[0] == 't') {
                return pair.substring(eq + 1)
            }
        }
        return null
    }

    private fun isValidToken(requestTarget: String): Boolean {
        val supplied = extractQueryToken(requestTarget) ?: return false
        return MessageDigest.isEqual(tokenBytes, supplied.toByteArray(Charsets.UTF_8))
    }

    private fun serveLoop(ss: ServerSocket) {
        while (!closed.get()) {
            val socket = try {
                ss.accept()
            } catch (_: Exception) {
                break
            }
            socket.use { s ->
                runCatching {
                    val deadlineMs = System.currentTimeMillis() + CONN_DEADLINE_MS
                    s.soTimeout = CONN_DEADLINE_MS.toInt()
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                    val requestLine = reader.readLine() ?: return@runCatching
                    val parts = requestLine.split(' ')
                    if (parts.size < 2) return@runCatching
                    val method = parts[0]
                    val target = parts[1]

                    var contentLength = 0
                    var headerLines = 0
                    var headerBytes = requestLine.length
                    while (true) {
                        if (System.currentTimeMillis() > deadlineMs) return@runCatching
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        headerLines++
                        headerBytes += line.length + 2
                        if (headerLines > MAX_HEADER_LINES || headerBytes > MAX_HEADER_BYTES) {
                            writeHttp(s.getOutputStream(), "431 Request Header Fields Too Large", "Header limit exceeded.")
                            return@runCatching
                        }
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }

                    val out = s.getOutputStream()
                    if (!isValidToken(target)) {
                        val fails = failedAttempts.incrementAndGet()
                        writeHttp(out, "403 Forbidden", "Invalid or expired setup token.")
                        if (fails >= MAX_FAILED_ATTEMPTS) {
                            close()
                        }
                        return@runCatching
                    }

                    if (method == "POST") {
                        if (contentLength > MAX_BODY_BYTES) {
                            writeHttp(out, "413 Payload Too Large", "Body exceeds $MAX_BODY_BYTES bytes.")
                            return@runCatching
                        }
                        val buf = CharArray(contentLength.coerceIn(0, MAX_BODY_BYTES))
                        var read = 0
                        while (read < buf.size) {
                            if (System.currentTimeMillis() > deadlineMs) return@runCatching
                            val n = reader.read(buf, read, buf.size - read)
                            if (n <= 0) break
                            read += n
                        }
                        val body = String(buf, 0, read)
                        val value = body.split("&")
                            .firstOrNull { it.startsWith("value=") }
                            ?.substringAfter("value=")
                            ?.let { URLDecoder.decode(it, "UTF-8").trim() }
                            .orEmpty()
                        if (value.isNotBlank()) {
                            writeHttp(out, "200 OK", "Sent to DaoTV! You can close this page.")
                            onSubmitted(value)
                            close()
                        } else {
                            writeHttp(out, "400 Bad Request", "Empty value submitted.")
                        }
                    } else {
                        val html = """
                            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                            <title>DaoTV Quick Setup</title></head>
                            <body style="font-family:sans-serif;background:#111;color:#fff;padding:24px;">
                            <h2 style="color:#D4AF37">DaoTV Quick Setup</h2>
                            <form method="POST" action="/?t=$token">
                            <label>$fieldLabel</label><br><br>
                            <input name="value" style="width:100%;padding:12px;font-size:16px;" required>
                            <br><br><button type="submit" style="padding:12px 24px;font-size:16px;background:#D4AF37;border:none;">Send to TV</button>
                            </form></body></html>
                        """.trimIndent()
                        writeHttp(out, "200 OK", html, "text/html; charset=utf-8")
                    }
                }
            }
        }
    }

    private fun writeHttp(
        out: java.io.OutputStream,
        status: String,
        body: String,
        contentType: String = "text/plain; charset=utf-8"
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun findLocalIpv4Address(): Inet4Address? {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return addr
                    }
                }
            }
            null
        }.getOrNull()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        executor.shutdownNow()
    }
}
