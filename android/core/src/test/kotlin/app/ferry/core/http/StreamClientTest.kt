package app.ferry.core.http

import app.ferry.core.BytesSource
import app.ferry.core.HostPort
import app.ferry.core.Opened
import app.ferry.core.http.StreamFixtures.HashingReceiver
import app.ferry.core.http.StreamFixtures.TWO_GB
import app.ferry.core.net.FerryClient
import app.ferry.core.net.FerryException
import app.ferry.core.net.FerryHttp
import app.ferry.core.upload.UploadItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream

/**
 * 2.3 Ph44, the proof of CP318: 2 GB from the real [FerryClient] into `MiniHttpServer.stream`, with a heap of 256 MB
 * (`core/build.gradle.kts`): constant memory, cut at 1 GB from either side, a silent sender, a slow receiver, and a
 * refusal that the client reads although it is still sending.
 */
class StreamClientTest {
    private val servers = mutableListOf<MiniHttpServer>()

    @After fun tearDown() = servers.forEach { it.close() }

    private fun server(limits: StreamLimits = StreamLimits(), handler: StreamHandler): Pair<MiniHttpServer, FerryClient> {
        val s = MiniHttpServer(0, MiniHttpConfig(stream = limits), log = { println("[server] $it") })
        servers += s
        s.route("GET", "/api/v1/info") { _, res ->
            res.json(200, """{"app":"ferry","protocol":2,"name":"T","device_type":"phone","capabilities":["fs","upload","sha256_trailer"]}""")
        }
        s.stream("POST", "/api/v1/upload", handler)
        val port = s.start()
        val c = FerryClient(FerryHttp.newClient(null, "Test phone"), HostPort("127.0.0.1", port))
        runBlocking { c.info() }
        assertTrue(c.sha256Trailer)
        return s to c
    }

    private suspend fun FerryClient.send(size: Long, src: InputStream = StreamFixtures.source(size), progress: (Long) -> Unit = {}) =
        upload(UploadItem(1, BytesSource(ByteArray(0)), "film.mp4", size, null), Opened(src, size), progress)

    private fun waitFor(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val t0 = System.nanoTime()
        while (!cond()) {
            if (System.nanoTime() - t0 > timeoutMs * 1_000_000) throw AssertionError("timed out: $what")
            Thread.sleep(10)
        }
    }

    @Test fun heapIsLimited() {
        val mb = Runtime.getRuntime().maxMemory() shr 20
        assertTrue("the proof needs -Xmx256m, it is $mb MB", mb <= 256)
    }

    @Test fun twoGigabytesWithConstantMemory() {
        val r = HashingReceiver()
        val (_, c) = server(handler = r)
        val expected = StreamFixtures.sha256(StreamFixtures.source(TWO_GB))
        var last = 0L
        val t0 = System.nanoTime()
        val peak = StreamFixtures.peakHeapMb {
            val reply = runBlocking { c.send(TWO_GB) { last = it } }
            assertEquals("saved", reply.result)
            assertEquals(TWO_GB, reply.bytes)
        }
        println("FERRY_NOTE stream client: $TWO_GB bytes in ${(System.nanoTime() - t0) / 1_000_000} ms, heap in use $peak MB, " +
            "heap limit ${Runtime.getRuntime().maxMemory() shr 20} MB")
        assertEquals(TWO_GB, last)
        assertEquals(listOf("film.mp4 $TWO_GB $expected"), r.placed.toList())
        assertEquals(0, r.aborted.size)
        assertTrue("$peak MB", peak < 100)
    }

    /** The way a phone will do it: the same through `FsRoutes`, order of checks, trailer and commit included. */
    @Test fun twoGigabytesThroughFsRoutes() {
        val r = StreamFixtures.CountingReceiver()
        val s = MiniHttpServer(0, log = { println("[server] $it") })
        servers += s
        StreamFixtures.routes(r).install(s)
        val c = FerryClient(FerryHttp.newClient(null, "Test phone"), HostPort("127.0.0.1", s.start()))
        val t0 = System.nanoTime()
        val peak = StreamFixtures.peakHeapMb {
            val reply = runBlocking { c.info(); c.send(TWO_GB) }
            assertEquals("saved film.mp4 $TWO_GB true true", "${reply.result} ${reply.savedAs} ${reply.bytes} ${reply.verified} ${reply.dateKept}")
        }
        println("FERRY_NOTE stream client through FsRoutes: $TWO_GB bytes in ${(System.nanoTime() - t0) / 1_000_000} ms, heap in use $peak MB")
        assertEquals(listOf("film.mp4 $TWO_GB ${StreamFixtures.sha256(StreamFixtures.source(TWO_GB))}"), r.placed.toList())
        assertEquals(TWO_GB, r.received.get())
        assertEquals(0, r.aborted.size)
        assertTrue("$peak MB", peak < 100)
    }

    @Test fun cancelledAtOneGigabyte() {
        val r = HashingReceiver()
        val (s, c) = server(handler = r)
        val reached = CompletableDeferred<Unit>()
        runBlocking {
            val job = async(Dispatchers.IO) { c.send(TWO_GB) { if (it >= 1L shl 30) reached.complete(Unit) } }
            withTimeout(120_000) { reached.await() }
            job.cancel()
            try {
                job.await()
                fail("not cancelled")
            } catch (e: CancellationException) {
            }
        }
        waitFor("abort") { r.aborted.size == 1 }
        assertTrue("${r.aborted}", r.aborted[0] in (900L shl 20) until TWO_GB)
        assertEquals(0, r.placed.size)
        waitFor("slot free") { s.activeConnections == 0 }
        assertEquals("saved", runBlocking { c.send(1_000) }.result)
    }

    @Test fun receiverGoneAtOneGigabyte() {
        var server: MiniHttpServer? = null
        val (s, c) = server { _, _, body, _ ->
            val b = ByteArray(64 * 1024)
            var got = 0L
            while (got < 1L shl 30) got += body.read(b)
            server!!.close()
        }
        server = s
        try {
            runBlocking { c.send(TWO_GB) }
            fail("sent")
        } catch (e: FerryException.ConnectionLost) {
            assertEquals("never taken for sent", false, e.bodyFullySent)
        }
    }

    /** The phone's file stops coming (a cloud photo, a frozen app): the server lets go, the client sees a lost connection. */
    @Test fun silentSender() {
        val r = HashingReceiver()
        val (s, c) = server(StreamLimits(stallMs = 700), r)
        val src = StreamFixtures.source(50L shl 20)
        val silent = object : InputStream() {
            var given = 0
            override fun read() = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (given > 10 shl 20 && r.aborted.isEmpty()) waitFor("server lets go", 10_000) { r.aborted.isNotEmpty() }
                return src.read(b, off, len).also { given += it }
            }
        }
        try {
            runBlocking { c.send(50L shl 20, silent) }
            fail("sent")
        } catch (e: FerryException.ConnectionLost) {
            assertEquals(false, e.bodyFullySent)
        }
        assertEquals(0, r.placed.size)
        waitFor("slot free") { s.activeConnections == 0 }
    }

    @Test fun slowReceiver() {
        val r = HashingReceiver(pauseMs = 15)
        val (_, c) = server(StreamLimits(stallMs = 700), r)
        val size = 200L shl 20
        val peak = StreamFixtures.peakHeapMb { assertEquals("saved", runBlocking { c.send(size) }.result) }
        assertEquals(size, r.received.get())
        assertTrue("$peak MB", peak < 100)
    }

    /** Refused at once or in the middle, while the client is writing: the client gets the code, not a lost connection. */
    @Test fun refusalIsReadWhileSending() {
        for ((code, readFirst) in listOf(409 to 0L, 503 to 0L, 507 to (40L shl 20))) {
            val (s, c) = server { _, _, body, res ->
                val b = ByteArray(64 * 1024)
                var got = 0L
                while (got < readFirst) {
                    val n = body.read(b)
                    if (n < 0) break
                    got += n
                }
                res.json(code, """{"result":"error","reason":"r$code","message":"m$code"}""")
            }
            for (size in listOf(100_000L, 5L shl 20, 60L shl 20)) refused(c, size, code)
            waitFor("slots free") { s.activeConnections == 0 }
        }
    }

    /** The same with 2 GB, ten in a row: also on Windows, where a cut connection loses the answer (B510). */
    @Test fun refusalOfTwoGigabytesIsRead() {
        val (_, c) = server { _, _, _, res -> res.json(409, """{"result":"error","reason":"wrong_device","message":"m409"}""") }
        val t0 = System.nanoTime()
        var lost = 0
        repeat(10) {
            try {
                refused(c, TWO_GB, 409)
            } catch (e: FerryException.ConnectionLost) {
                lost++
            }
        }
        println("FERRY_NOTE stream client refused 2 GB: 10 times in ${(System.nanoTime() - t0) / 1_000_000} ms, answer lost $lost times")
        assertEquals("answers lost", 0, lost)
    }

    private fun refused(c: FerryClient, size: Long, code: Int) {
        try {
            val r = runBlocking { c.send(size) }
            fail("$size: $r")
        } catch (e: FerryException.Http) {
            assertEquals("$size", code, e.code)
            assertEquals("m$code", e.serverMessage)
            assertNull(e.why)
        } catch (e: FerryException.WrongDevice) { // 2.3 Ph45: the client knows this answer by now
            assertEquals("$size", code, 409)
        } catch (e: FerryException.DiskFull) {
            assertEquals("$size", code, 507)
        }
    }

    /** Two files at once, as the engine sends them, twice the limit in a row: none refused, none mixed. */
    @Test fun twoWorkersAreNeverBusy() {
        val r = HashingReceiver()
        val (_, c) = server(handler = r)
        runBlocking {
            List(2) { w ->
                async(Dispatchers.IO) { repeat(100) { i -> assertEquals("saved", c.send(3_000L, StreamFixtures.source(3_000, w * 100 + i)).result) } }
            }.forEach { it.await() }
        }
        assertEquals(200, r.placed.size)
        assertEquals(List(200) { StreamFixtures.sha256(StreamFixtures.source(3_000, it)) }.sorted(),
            r.placed.map { it.substringAfterLast(' ') }.sorted())
    }
}
