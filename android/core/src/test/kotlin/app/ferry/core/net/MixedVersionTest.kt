package app.ferry.core.net

import app.ferry.core.BytesSource
import app.ferry.core.HostPort
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.itemOf
import app.ferry.core.sha256
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import kotlin.random.Random

/**
 * 2.2 M223 / design §7.2 "mixed versions": a 2.1 PC (no `sha256_trailer` capability) gets the 2.1 body (no
 * trailer header, `Content-Length == size`) and its reply has no `verified`; a 2.2 PC gets the trailer.
 */
class MixedVersionTest {
    private class Seen(val headers: Map<String, String>, val body: ByteArray)

    /** Stub PC: `info` with [caps]; `upload` stores what it saw and answers like 2.1 (or 2.2 when [v22]). */
    private fun stub(caps: List<String>, v22: Boolean, seen: MutableList<Seen>): MiniHttpServer {
        val server = MiniHttpServer(0)
        val capsJson = caps.joinToString(",") { "\"$it\"" }
        server.route("GET", "/api/v1/info") { _, res ->
            res.json(200, """{"app":"ferry","protocol":2,"version":"2.1.185","name":"PC","capabilities":[$capsJson]}""")
        }
        server.route("POST", "/api/v1/upload") { req, res ->
            seen += Seen(req.headers, req.body ?: ByteArray(0))
            val name = req.query["name"] ?: ""
            val size = req.query["size"] ?: "0"
            val extra = if (v22) ""","verified":true""" else ""
            res.json(200, """{"result":"saved","saved_as":"$name","bytes":$size$extra}""")
        }
        return server
    }

    private fun client(port: Int) = FerryClient(FerryHttp.newClient(null, "JVM test"), HostPort("127.0.0.1", port))

    @Test
    fun legacyPcGetsNoTrailer(): Unit = runBlocking {
        val seen = Collections.synchronizedList(mutableListOf<Seen>())
        stub(listOf("receive", "outbox", "check_batch", "app_update", "discovery", "logs"), false, seen).use { s ->
            val c = client(s.start())
            c.info()
            assertFalse(c.sha256Trailer)
            val bytes = Random(7).nextBytes(10_000)
            val reply = c.upload(itemOf(bytes, "IMG_1.jpg"), BytesSource(bytes).open()) {}
            assertEquals("saved", reply.result)
            assertNull("2.1 PC: no verified field", reply.verified)
            val got = seen.single()
            assertNull(got.headers["x-ferry-sha256"])
            assertEquals("10000", got.headers["content-length"])
            assertArrayEquals(bytes, got.body)
        }
    }

    @Test
    fun pc22GetsTrailer(): Unit = runBlocking {
        val seen = Collections.synchronizedList(mutableListOf<Seen>())
        stub(listOf("receive", "sha256_trailer"), true, seen).use { s ->
            val c = client(s.start())
            c.info()
            assertTrue(c.sha256Trailer)
            val bytes = Random(8).nextBytes(10_000)
            val reply = c.upload(itemOf(bytes, "IMG_2.jpg"), BytesSource(bytes).open()) {}
            assertEquals(true, reply.verified)
            val got = seen.single()
            assertEquals("trailer", got.headers["x-ferry-sha256"])
            assertEquals("10064", got.headers["content-length"])
            assertArrayEquals(bytes, got.body.copyOfRange(0, 10_000))
            assertEquals(sha256(bytes), String(got.body, 10_000, 64, Charsets.US_ASCII))
        }
    }

    /** No `info` answer yet → the 2.1 body (safe: a 2.2 PC accepts it, unverified). */
    @Test
    fun noInfoYetMeansNoTrailer(): Unit = runBlocking {
        val seen = Collections.synchronizedList(mutableListOf<Seen>())
        stub(listOf("sha256_trailer"), true, seen).use { s ->
            val c = client(s.start())
            val bytes = ByteArray(5) { it.toByte() }
            c.upload(itemOf(bytes, "x.bin"), BytesSource(bytes).open()) {}
            assertNull(seen.single().headers["x-ferry-sha256"])
        }
    }

    @Test
    fun hashMismatchReplyIsMapped(): Unit = runBlocking {
        val server = MiniHttpServer(0)
        server.route("GET", "/api/v1/info") { _, res ->
            res.json(200, """{"app":"ferry","protocol":2,"name":"PC","capabilities":["sha256_trailer"]}""")
        }
        server.route("POST", "/api/v1/upload") { _, res ->
            res.json(422, """{"result":"error","reason":"hash_mismatch","message":"The file arrived damaged."}""")
        }
        server.use { s ->
            val c = client(s.start())
            c.info()
            val bytes = ByteArray(3)
            try {
                c.upload(itemOf(bytes, "y.bin"), BytesSource(bytes).open()) {}
                org.junit.Assert.fail("expected HashMismatch")
            } catch (e: FerryException.HashMismatch) {
                // expected
            }
        }
    }
}
