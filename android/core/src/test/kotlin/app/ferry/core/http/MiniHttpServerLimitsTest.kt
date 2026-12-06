package app.ferry.core.http

import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ControlValidation
import app.ferry.core.net.Refusal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections

/**
 * S5 aligned with the PC (design §7.5): 8 KB request line, ≤ 64 headers each ≤ 8 KB, control `text` ≤ 1 000;
 * plus the 2.2 refusals of `MiniHttpServer` (S1 peer filter, M202 guard) answered per M246.
 */
class MiniHttpServerLimitsTest {
    private val servers = mutableListOf<MiniHttpServer>()
    private val refused = Collections.synchronizedList(mutableListOf<String>())

    @After fun tearDown() = servers.forEach { it.close() }

    private fun server(peerFilter: (java.net.InetAddress) -> Refusal? = { null }): Int {
        val s = MiniHttpServer(0, peerFilter = peerFilter, onRefused = { p, r -> refused += "$p ${r.reason}" })
        servers += s
        s.route("GET", "/ok") { _, res -> res.json(200, """{"ok":true}""") }
        s.route("POST", "/api/v1/control") { _, res -> res.json(200, """{"ok":true}""") }
        return s.start()
    }

    private class Reply(val code: Int, val headers: String, val body: String)

    /** Sends [head] + [body] at once (like a client that doesn't wait), then reads everything. */
    private fun send(port: Int, head: String, body: ByteArray = ByteArray(0)): Reply {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 5_000)
            s.soTimeout = 10_000
            val out = s.getOutputStream()
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            try {
                out.write(body)
                out.flush()
            } catch (e: IOException) {
                // the server may have answered and half-closed already: read what it sent
            }
            val all = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = try { s.getInputStream().read(buf) } catch (e: IOException) { if (all.size() > 0) -1 else throw e }
                if (n < 0) break
                all.write(buf, 0, n)
            }
            val text = String(all.toByteArray(), Charsets.UTF_8)
            val end = text.indexOf("\r\n\r\n")
            assertTrue("no answer: '${text.take(100)}'", end > 0)
            return Reply(text.substring(9, 12).toInt(), text.substring(0, end), text.substring(end + 4))
        }
    }

    private fun get(port: Int, path: String, vararg headers: String) =
        send(port, "GET $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n")

    @Test fun requestLineOver8KbIs414() {
        val port = server()
        assertEquals(200, get(port, "/ok?x=" + "a".repeat(8000)).code)
        assertEquals(414, get(port, "/ok?x=" + "a".repeat(8 * 1024 + 10)).code)
    }

    @Test fun moreThan64HeadersIs431() {
        val port = server()
        assertEquals(200, get(port, "/ok", *Array(60) { "X-H$it: v" }).code) // + Host = 61
        assertEquals(431, get(port, "/ok", *Array(64) { "X-H$it: v" }).code) // + Host = 65
    }

    @Test fun headerLineOver8KbIs431() {
        val port = server()
        assertEquals(431, get(port, "/ok", "X-Big: " + "b".repeat(8 * 1024 + 1)).code)
    }

    @Test fun controlTextUpTo1000Chars() {
        assertNull(ControlValidation.problem(ControlRequest("text", text = "x".repeat(1000))))
        assertTrue(ControlValidation.problem(ControlRequest("text", text = "x".repeat(1001))) != null)
        assertEquals(200, ControlRequest.MAX_TEXT_SEND) // what a 2.2 phone sends (2.1 TVs accept 200)
    }

    @Test fun refusedPeerGets403BodyEvenAfterAPost() { // M232 + M246
        val port = server(peerFilter = { Refusal.NotHome })
        val r = send(port, "POST /api/v1/control HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nContent-Length: 4000\r\n\r\n", ByteArray(4000) { 'x'.code.toByte() })
        assertEquals(403, r.code)
        assertEquals("""{"reason":"not_home_network"}""", r.body)
        assertEquals(listOf("127.0.0.1 not_home_network"), refused.toList())
    }

    @Test fun refusedBrowserNavigationGetsThePage() {
        val port = server(peerFilter = { Refusal.NotHome })
        val r = get(port, "/", "Accept: text/html,application/xhtml+xml")
        assertEquals(403, r.code)
        assertTrue(r.headers, r.headers.contains("text/html"))
        assertTrue(r.body, r.body.contains(RefusalAnswer.HOME_ONLY_TEXT))
    }

    @Test fun badHostAndOriginAre403WithTheirReason() {
        val port = server()
        val host = send(port, "GET /ok HTTP/1.1\r\nHost: evil.example:$port\r\n\r\n")
        assertEquals(403, host.code)
        assertTrue(host.body, host.body.contains(RefusalAnswer.HOME_ONLY_TEXT)) // every host refusal is the page
        val origin = get(port, "/ok", "Origin: http://evil")
        assertEquals(403, origin.code)
        assertEquals("""{"reason":"origin"}""", origin.body)
        val site = get(port, "/ok", "Sec-Fetch-Site: cross-site")
        assertEquals("""{"reason":"origin"}""", site.body)
        val post = send(port, "POST /api/v1/control HTTP/1.1\r\nHost: 127.0.0.1\r\nOrigin: http://evil\r\nContent-Length: 3000\r\n\r\n", ByteArray(3000))
        assertEquals(403, post.code)
        assertEquals(listOf("127.0.0.1 host", "127.0.0.1 origin", "127.0.0.1 origin", "127.0.0.1 origin"), refused.toList())
        assertEquals(200, get(port, "/ok", "Sec-Fetch-Site: none", "Accept: text/html").code) // a navigation
    }

    @Test fun defaultPeerFilterAnswersLoopback() {
        val s = MiniHttpServer(0).also { servers += it }
        s.route("GET", "/ok") { _, res -> res.json(200, "{}") }
        val port = s.start()
        assertEquals(200, get(port, "/ok").code)
    }
}
