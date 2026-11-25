package com.github.andreyasadchy.xtra.ui.login

import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * A tiny HTTP server on the local network for logging in to Kick without typing on the TV: the TV shows a QR code with
 * the address, the phone or the computer opens it and pastes the Kick token or the `session_token` cookie value in a
 * form. The path of the page contains a random secret, so only the one who sees the QR code on the TV can use it.
 * The server accepts one valid login, [onToken] says whether the pasted text was accepted (null) or why not (a message).
 */
class CompanionLoginServer(
    private val onToken: suspend (String) -> String?,
) {

    private var server: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val secret: String = ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    @Volatile
    private var stopped = false

    /** The address of the page for a phone on the same network, null when there is no network or the server is not started. */
    var url: String? = null
        private set

    fun start(): String? {
        if (server != null) return url
        val socket = runCatching { ServerSocket(0) }.getOrNull() ?: return null
        val address = localAddress() ?: run {
            runCatching { socket.close() }
            return null
        }
        server = socket
        url = "http://${address.hostAddress}:${socket.localPort}/$secret"
        executor.execute {
            while (!stopped && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    break
                }
                executor.execute { handle(client) }
            }
        }
        return url
    }

    fun stop() {
        stopped = true
        runCatching { server?.close() }
        server = null
        executor.shutdownNow()
    }

    private fun handle(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = 5000
                val input = socket.getInputStream()
                val head = readHead(input) ?: return
                val lines = head.split("\r\n")
                val parts = lines.firstOrNull()?.split(' ').orEmpty()
                if (parts.size < 2) return
                val method = parts[0]
                val path = parts[1].substringBefore('?')
                val output = socket.getOutputStream()
                if (path != "/$secret") {
                    respond(output, 404, page("Not found", "<p>Open the address shown on the TV.</p>"))
                    return
                }
                when (method) {
                    "GET" -> respond(output, 200, form(null))
                    "POST" -> {
                        val length = lines.firstOrNull { it.startsWith("Content-Length:", true) }
                            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                        if (length <= 0 || length > MAX_BODY) {
                            respond(output, 413, form("The text is empty or too long."))
                            return
                        }
                        val body = readBody(input, length)
                        val token = body.split('&')
                            .firstOrNull { it.startsWith("token=") }
                            ?.substringAfter('=')
                            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
                            ?.trim()
                        if (token.isNullOrBlank()) {
                            respond(output, 400, form("Paste the token first."))
                            return
                        }
                        val error = runBlocking { onToken(token) }
                        if (error == null) {
                            respond(output, 200, page("Done", "<h2>Logged in ✓</h2><p>You can go back to the TV.</p>"))
                        } else {
                            respond(output, 200, form(error))
                        }
                    }
                    else -> respond(output, 405, page("Error", "<p>Method not allowed.</p>"))
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
            }
        }
    }

    private fun readHead(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var matched = 0
        val end = byteArrayOf(13, 10, 13, 10)
        while (out.size() < MAX_HEAD) {
            val b = input.read()
            if (b < 0) return null
            out.write(b)
            matched = if (b.toByte() == end[matched]) matched + 1 else if (b.toByte() == end[0]) 1 else 0
            if (matched == 4) return out.toString(Charsets.ISO_8859_1.name())
        }
        return null
    }

    private fun readBody(input: InputStream, length: Int): String {
        val buffer = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n < 0) break
            read += n
        }
        return String(buffer, 0, read, Charsets.UTF_8)
    }

    private fun respond(output: java.io.OutputStream, code: Int, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val status = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            413 -> "Payload Too Large"
            else -> "Error"
        }
        val head = "HTTP/1.1 $code $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.ISO_8859_1))
        output.write(bytes)
        output.flush()
    }

    private fun form(error: String?): String = page(
        "Xtra Kick TV login",
        """
        <h2>Log in on the TV</h2>
        <p>Log in to <b>kick.com</b> in this browser, then copy the value of the <code>session_token</code> cookie
        (browser developer tools &rarr; Application/Storage &rarr; Cookies &rarr; kick.com) and paste it here.
        A Kick bearer token works too.</p>
        ${if (error != null) "<p class=\"err\">${escape(error)}</p>" else ""}
        <form method="post">
          <textarea name="token" rows="5" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="session_token or bearer token"></textarea>
          <button type="submit">Log in</button>
        </form>
        <p class="note">The token is sent only to the TV on your local network and stays on it. It gives access to your Kick
        account: do not share it.</p>
        """.trimIndent()
    )

    private fun page(title: String, body: String): String = """
        <!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>${escape(title)}</title>
        <style>
        body{font-family:sans-serif;background:#0b0e0f;color:#fff;margin:0;padding:24px;max-width:640px}
        h2{color:#53fc18} textarea{width:100%;box-sizing:border-box;background:#191b1f;color:#fff;border:1px solid #53fc18;border-radius:8px;padding:10px;font-size:16px}
        button{margin-top:12px;background:#53fc18;color:#000;border:0;border-radius:8px;padding:12px 28px;font-size:18px;font-weight:bold}
        code{background:#191b1f;padding:2px 5px;border-radius:4px} .err{color:#ff9a8a} .note{color:#9aa0a6;font-size:14px}
        </style></head><body>$body</body></html>
    """.trimIndent()

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun localAddress(): InetAddress? {
        val addresses = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrNull().orEmpty()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        return addresses.firstOrNull { it.isSiteLocalAddress } ?: addresses.firstOrNull()
    }

    private companion object {
        const val MAX_HEAD = 8 * 1024
        const val MAX_BODY = 16 * 1024
    }
}
