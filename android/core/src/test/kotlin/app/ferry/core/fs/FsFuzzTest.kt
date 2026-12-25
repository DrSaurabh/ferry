package app.ferry.core.fs

import app.ferry.core.http.MiniHttpConfig
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.http.StreamLimits
import app.ferry.core.util.PercentEncode
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 2.3 Ph44 (rule 0, clauses 10 and 12): the fuzz list of the PC (`pc/tests/test_fuzz.py`) against `FsRoutes`: 4000 random,
 * oversized and truncated requests. Never a 500, nothing for the log, nothing kept that wasn't whole, and it goes on answering.
 */
class FsFuzzTest {
    private val log = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val server = MiniHttpServer(0, MiniHttpConfig(readTimeoutMs = 2_000, stream = StreamLimits(stallMs = 2_000)), log = { log += it })
    private val m = FsMemory()

    @After fun tearDown() = server.close()

    private val methods = listOf("GET", "GET", "HEAD", "POST", "POST", "PUT", "DELETE", "OPTIONS", "get", "G\u0000T", "", "POST /x")
    private val headerNames = listOf("Content-Length", "Range", "If-Range", "Host", "Origin", "Sec-Fetch-Site", "X-Ferry-Batch",
        "X-Ferry-Sha256", "X-Ferry-Device", "X-Ferry-Device-Id", "X-Ferry-Device-Type", "X-Ferry-To", "X-Ferry-Taken",
        "User-Agent", "Accept", "Transfer-Encoding", "Expect")
    private val paths = listOf(FsRoutes.INFO, FsRoutes.ROOTS, FsRoutes.LIST, FsRoutes.FILE, FsRoutes.HASH, FsRoutes.THUMB, FsRoutes.UPLOAD,
        FsRoutes.LIST, FsRoutes.FILE, FsRoutes.UPLOAD, "/api/v1/fs/", "/api/v1/upload/..", "/../../etc/passwd", "//", "*", "", "/api/v1/check-batch")

    private fun <T> Random.of(l: List<T>) = l[nextInt(l.size)]

    private fun value(r: Random): String = r.of(listOf("", "0", "-1", "1", "${r.nextInt(1 shl 20)}", "${1L shl 62}", "9".repeat(40), "bytes=0-",
        "bytes=-5", "bytes=5-1", "bytes=0-0,1-1", "trailer", "TRAILER", "abc;1;2", "ab12;99;1", "x".repeat(3000), "192.168.1.23:8765",
        "evil.example", "http://evil", "cross-site", "none", "text/html", "chunked", "100-continue", "0123456789abcdef", "yes",
        String(r.nextBytes(20), Charsets.ISO_8859_1)))

    private fun query(r: Random) = List(r.nextInt(7)) {
        val v = r.of(listOf(value(r), "IMG_${r.nextInt(10)}.jpg", "files", "a.txt", "..%2f..%2fx", "CON", "a".repeat(300), "%00", "%ff%fe",
            "न.jpg", " .", "a/b\\c", "%", "%zz"))
        r.of(listOf("name", "size", "mtime", "p", "p", "root", "root", "sort", "offset", "limit", "fresh", "x", "")) + "=" +
            v.map { if (it == '%') "%" else PercentEncode.utf8("$it") }.joinToString("")
    }.joinToString("&")

    private fun case(r: Random): ByteArray {
        val kind = r.nextDouble()
        if (kind < 0.1) return r.nextBytes(r.nextInt(300))
        val q = query(r)
        val line = r.of(methods) + " " + r.of(paths) + (if (q.isEmpty()) "" else "?$q") + " " + r.of(listOf("HTTP/1.0", "HTTP/1.1", "HTTP/1.1", "HTTP/9", "")) + "\r\n"
        val heads = List(r.nextInt(9)) { r.of(headerNames) + ": " + value(r) + "\r\n" }.joinToString("")
        val raw = (line + heads + "\r\n").toByteArray() + r.nextBytes(r.of(listOf(0, 0, 1, 10, 64, 100, 2000)))
        return if (kind < 0.3) raw.copyOf(r.nextInt(raw.size + 1)) else raw // truncated anywhere
    }

    /** An upload that is right but for one thing, so that the cases really reach the receiver. */
    private fun nearlyRight(r: Random): Pair<ByteArray, Boolean> {
        val b = r.nextBytes(r.nextInt(5_000))
        val raw = FsHttp.request("POST", "/api/v1/upload?name=f${r.nextInt(5)}.bin&size=${b.size}",
            listOf("Content-Length" to "${b.size + 64}", "X-Ferry-Sha256" to "trailer"), b + app.ferry.core.sha256(b).toByteArray())
        return when (r.nextInt(4)) {
            0 -> raw to true
            1 -> raw.copyOf(r.nextInt(raw.size)) to false
            2 -> raw.also { val i = raw.size - 1 - r.nextInt(64 + b.size); it[i] = (it[i] + 1).toByte() } to false
            else -> (raw + ByteArray(10)) to true // more than Content-Length is not read
        }
    }

    @Test fun neverA500AndKeepsServing() {
        m.source.files[listOf("a.txt")] = "hello".toByteArray()
        m.source.files[listOf("IMG_1.jpg")] = ByteArray(50)
        m.routes.install(server)
        val port = server.start()
        val codes = java.util.TreeMap<Int, Int>()
        for (seed in 0..1) {
            val r = Random(seed)
            repeat(1_500) {
                val raw = case(r)
                val code = FsHttp.raw(port, raw, end = true)?.code ?: 0
                codes[code] = (codes[code] ?: 0) + 1
                assertFalse("$code for ${String(raw, Charsets.ISO_8859_1).take(500)}", code in 500..599)
            }
            repeat(500) {
                val (raw, right) = nearlyRight(r)
                val code = FsHttp.raw(port, raw, end = true)?.code ?: 0
                codes[code] = (codes[code] ?: 0) + 1
                assertEquals(right, code == 200)
            }
        }
        println("FERRY_NOTE fuzz against FsRoutes: $codes, ${m.inbox.files.size} files kept, ${m.inbox.aborted.get()} given up")
        assertTrue("$codes", codes.size >= 8)
        assertEquals(emptyList<String>(), log.filter { !it.startsWith("http server on port") })
        assertArrayEquals("hello".toByteArray(), m.source.files[listOf("a.txt")])
        assertEquals(2, m.source.files.size)
        assertEquals("every upload that began has ended", m.inbox.begun.get(), m.inbox.aborted.get() + m.recv.count { it.placed != null })
        assertEquals(200, FsHttp.get(port, "/api/v1/info").code)
    }
}
