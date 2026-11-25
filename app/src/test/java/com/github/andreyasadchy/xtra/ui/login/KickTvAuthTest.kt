package com.github.andreyasadchy.xtra.ui.login

import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KickTvAuthTest {

    @Test
    fun normalizesPastedTokens() {
        assertEquals("abc123", KickTvAuth.normalizeToken("abc123"))
        assertEquals("abc123", KickTvAuth.normalizeToken("  Bearer abc123 \n"))
        assertEquals("abc123", KickTvAuth.normalizeToken("session_token=abc123; other=1"))
        assertEquals("123|abc", KickTvAuth.normalizeToken("a=b; session_token=123%7Cabc"))
        assertEquals("abc123", KickTvAuth.normalizeToken("session_token\tabc123\tkick.com\t/"))
        assertNull(KickTvAuth.normalizeToken("two words"))
        assertNull(KickTvAuth.normalizeToken("   "))
    }

    @Test
    fun companionServerAcceptsTokenOnSecretPathOnly() {
        var received: String? = null
        val server = CompanionLoginServer { token -> received = token; null }
        val url = server.start()
        if (url == null) return // no network interface in the test environment
        try {
            fun request(target: String, body: String? = null): Int {
                val c = URL(target).openConnection() as HttpURLConnection
                if (body != null) {
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                return c.responseCode
            }
            val base = url.substringBeforeLast('/')
            assertEquals(404, request("$base/wrong"))
            assertEquals(200, request(url))
            assertEquals(200, request(url, "token=tok%7C1"))
            assertEquals("tok|1", received)
        } finally {
            server.stop()
        }
    }
}
