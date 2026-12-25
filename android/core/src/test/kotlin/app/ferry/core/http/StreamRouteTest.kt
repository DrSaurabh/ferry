package app.ferry.core.http

import app.ferry.core.http.StreamFixtures.HashingReceiver
import app.ferry.core.http.StreamFixtures.TWO_GB
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 2.3 Ph44 (CP318, design §2.3): `MiniHttpServer.stream` with senders written by hand on raw sockets: 2 GB, a connection
 * cut at 1 GB, a silent sender, a slow receiver, refusals while the sender is still writing, and the limits.
 * `StreamClientTest` does the same with the real `FerryClient`.
 */
class StreamRouteTest {
    private val servers = mutableListOf<MiniHttpServer>()
    private val sockets = java.util.Collections.synchronizedList(mutableListOf<Socket>())

    @After fun tearDown() {
        sockets.forEach { runCatching { it.close() } }
        servers.forEach { it.close() }
    }

    private fun server(handler: StreamHandler, limits: StreamLimits = StreamLimits(), config: MiniHttpConfig = MiniHttpConfig()): Pair<MiniHttpServer, Int> {
        val s = MiniHttpServer(0, config.copy(stream = limits), log = { println("[server] $it") })
        servers += s
        s.stream("POST", "/up", handler)
        s.route("POST", "/small") { req, res -> res.json(200, """{"n":${req.body?.size}}""") }
        s.route("GET", "/ok") { _, res -> res.json(200, "{}") }
        return s to s.start()
    }

    private fun connect(port: Int): Socket = Socket().also {
        sockets += it
        it.connect(InetSocketAddress("127.0.0.1", port), 5_000)
        it.soTimeout = 30_000
    }

    private fun Socket.head(length: Any?, extra: String = "", path: String = "/up?name=x") = getOutputStream().apply {
        val cl = if (length == null) "" else "Content-Length: $length\r\n"
        write("POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\n$cl$extra\r\n".toByteArray(Charsets.ISO_8859_1))
        flush()
    }

    /** The whole answer; "" = closed without one. */
    private fun Socket.answer(): String {
        val out = ByteArrayOutputStream()
        val b = ByteArray(8192)
        while (true) {
            val n = try { getInputStream().read(b) } catch (e: java.net.SocketTimeoutException) { throw e } catch (e: IOException) { -1 }
            if (n < 0) return String(out.toByteArray(), Charsets.UTF_8)
            out.write(b, 0, n)
        }
    }

    private fun String.code() = if (isEmpty()) 0 else substring(9, 12).toInt()

    /** Sends [size] bytes and their trailer, or as many as go; true = all were taken. */
    private fun Socket.send(size: Long, stopAt: Long = size, trailer: Boolean = true): Boolean {
        val src = StreamFixtures.source(size)
        val out = getOutputStream()
        val b = ByteArray(256 * 1024)
        var sent = 0L
        try {
            while (sent < stopAt) {
                val n = src.read(b, 0, minOf(b.size.toLong(), stopAt - sent).toInt())
                out.write(b, 0, n)
                sent += n
            }
            if (trailer) out.write(StreamFixtures.sha256(StreamFixtures.source(size)).toByteArray())
            out.flush()
        } catch (e: IOException) {
            return false
        }
        return true
    }

    private fun waitFor(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean): Long {
        val t0 = System.nanoTime()
        while (!cond()) {
            if (System.nanoTime() - t0 > timeoutMs * 1_000_000) throw AssertionError("timed out: $what")
            Thread.sleep(10)
        }
        return (System.nanoTime() - t0) / 1_000_000
    }

    @Test fun twoGigabytesWithConstantMemory() {
        val r = HashingReceiver()
        val (_, port) = server(r)
        val t0 = System.nanoTime()
        val peak = StreamFixtures.peakHeapMb {
            connect(port).use { s ->
                s.head(TWO_GB + 64)
                assertTrue(s.send(TWO_GB))
                val a = s.answer()
                assertEquals(a, 200, a.code())
            }
        }
        println("FERRY_NOTE stream raw: $TWO_GB bytes in ${(System.nanoTime() - t0) / 1_000_000} ms, heap in use $peak MB, " +
            "heap limit ${Runtime.getRuntime().maxMemory() shr 20} MB")
        assertEquals(TWO_GB, r.received.get())
        assertEquals(1, r.placed.size)
        assertTrue("$peak MB", peak < 100)
    }

    @Test fun connectionCutAtOneGigabyteIsAnErrorForTheReceiver() {
        val r = HashingReceiver()
        val (s, port) = server(r)
        val c = connect(port)
        c.head(TWO_GB + 64)
        assertTrue(c.send(TWO_GB, stopAt = 1L shl 30, trailer = false))
        c.close()
        waitFor("abort") { r.aborted.size == 1 }
        assertEquals(1L shl 30, r.aborted[0])
        assertEquals(0, r.placed.size)
        waitFor("slot free") { s.activeConnections == 0 }
        connect(port).use { n -> n.head(1000 + 64); assertTrue(n.send(1000)); assertEquals(200, n.answer().code()) }
    }

    /** Rule 0, clause 5, through `FsRoutes`: cut at 1 GB → `abort` once, nothing placed, and the next file arrives. */
    @Test fun cutAtOneGigabyteAbortsTheReceiver() {
        val r = StreamFixtures.CountingReceiver()
        val s = MiniHttpServer(0).also { servers += it }
        StreamFixtures.routes(r).install(s)
        val port = s.start()
        fun head(size: Long) = connect(port).apply { head(size + 64, "X-Ferry-Sha256: trailer\r\n", "/api/v1/upload?name=film.mp4&size=$size") }
        val c = head(TWO_GB)
        assertTrue(c.send(TWO_GB, stopAt = 1L shl 30, trailer = false))
        c.close()
        waitFor("abort") { r.aborted.size == 1 }
        assertEquals(listOf(1L shl 30), r.aborted.toList())
        assertEquals(0, r.placed.size)
        waitFor("slot free") { s.activeConnections == 0 }
        head(1_000).use { n -> assertTrue(n.send(1_000)); assertEquals(200, n.answer().code()) }
        assertEquals(1, r.placed.size)
    }

    /** Only the sending half ends (a proxy or a dying app): still never taken for a complete file. */
    @Test fun halfClosedSenderIsAnErrorToo() {
        val r = HashingReceiver()
        val (_, port) = server(r)
        val c = connect(port)
        c.head(5_000_000 + 64)
        c.send(5_000_000, stopAt = 1_000_000, trailer = false)
        c.shutdownOutput()
        assertEquals("", c.answer())
        assertEquals(listOf(1_000_000L), r.aborted.toList())
        assertEquals(0, r.placed.size)
    }

    @Test fun silentSenderIsCutAfterTheStallLimit() {
        val r = HashingReceiver()
        val (s, port) = server(r, StreamLimits(stallMs = 700))
        val c = connect(port)
        c.head(5_000_000 + 64)
        c.send(5_000_000, stopAt = 300_000, trailer = false)
        val t0 = System.nanoTime()
        assertEquals("", c.answer())
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("FERRY_NOTE stream stall: cut after $ms ms (limit 700)")
        assertTrue("$ms", ms in 500..5_000)
        assertEquals(listOf(300_000L), r.aborted.toList())
        waitFor("slot free") { s.activeConnections == 0 }
    }

    /** Pauses shorter than the limit are no stall, however many there are. */
    @Test fun slowSenderIsNotCut() {
        val r = HashingReceiver()
        val (_, port) = server(r, StreamLimits(stallMs = 700))
        connect(port).use { c ->
            c.head(1_000 + 64)
            val all = StreamFixtures.source(1_000).readBytes() + StreamFixtures.sha256(StreamFixtures.source(1_000)).toByteArray()
            for (i in 0 until 6) {
                c.getOutputStream().write(all, i * 200, minOf(200, all.size - i * 200).coerceAtLeast(0))
                if (i < 5) Thread.sleep(300)
            }
            assertEquals(200, c.answer().code())
        }
    }

    @Test fun slowReceiverSlowsTheSenderAndNothingIsLost() {
        val r = HashingReceiver(pauseMs = 15)
        val (_, port) = server(r, StreamLimits(stallMs = 700))
        val size = 200L shl 20
        val peak = StreamFixtures.peakHeapMb {
            connect(port).use { c ->
                c.head(size + 64)
                assertTrue(c.send(size))
                assertEquals(200, c.answer().code())
            }
        }
        assertEquals(size, r.received.get())
        assertTrue("$peak MB", peak < 100)
    }

    /** Refused after the head, the sender goes on writing: it ends normally and reads the answer (≤ [MiniHttpServer.READ_OFF_BYTES]). */
    @Test fun refusalWhileTheSenderIsWriting() {
        val (s, port) = server({ _, _, _, res -> res.json(409, """{"reason":"wrong_device"}""") })
        for (size in listOf(0L, 1L, 100_000L, 60L shl 20)) {
            connect(port).use { c ->
                c.head(size + 64)
                assertTrue("$size", c.send(size))
                val a = c.answer()
                assertEquals("$size: $a", 409, a.code())
                assertTrue(a, a.endsWith("""{"reason":"wrong_device"}"""))
            }
        }
        waitFor("slots free") { s.activeConnections == 0 }
    }

    /** Refused in the middle, after some of the body was read. */
    @Test fun refusalInTheMiddle() {
        val (_, port) = server({ _, _, body, res ->
            val b = ByteArray(64 * 1024)
            repeat(50) { body.read(b) }
            res.json(507, """{"reason":"disk_full"}""")
        })
        connect(port).use { c ->
            c.head((30L shl 20) + 64)
            assertTrue(c.send(30L shl 20))
            val a = c.answer()
            assertEquals(a, 507, a.code())
            assertTrue(a, a.startsWith("HTTP/1.1 507 Insufficient Storage"))
        }
    }

    /** A 2 GB file that is refused isn't taken to its end, and the refused sender doesn't hold the connection. */
    @Test fun refusedTwoGigabytesAreNotReadToTheEnd() {
        val (s, port) = server({ _, _, _, res -> res.json(409, "{}") })
        connect(port).use { c ->
            c.head(TWO_GB + 64)
            val t0 = System.nanoTime()
            assertFalse(c.send(TWO_GB))
            println("FERRY_NOTE stream refused 2 GB: the sender was stopped after ${(System.nanoTime() - t0) / 1_000_000} ms, answer '${c.answer().take(12)}'")
        }
        waitFor("slot free") { s.activeConnections == 0 }
        val silent = connect(port)
        silent.head(TWO_GB + 64) // refused and then says nothing
        assertEquals(409, silent.answer().code())
        val ms = waitFor("silent refused sender let go", 6_000) { s.activeConnections == 0 }
        println("FERRY_NOTE stream refused, silent sender: let go after $ms ms")
    }

    @Test fun lengthIsRequired() {
        var calls = 0
        val (_, port) = server({ _, _, _, res -> calls++; res.json(200, "{}") })
        assertEquals(411, connect(port).apply { head(null) }.answer().code())
        assertEquals(411, connect(port).apply { head(null, "Transfer-Encoding: chunked\r\n") }.answer().code())
        assertEquals(411, connect(port).apply { head(5, "Transfer-Encoding: chunked\r\n") }.answer().code())
        for (bad in listOf("-1", "x", "", "99999999999999999999", "5, 5"))
            assertEquals(bad, 400, connect(port).apply { head(bad) }.answer().code())
        assertEquals(0, calls)
    }

    @Test fun otherRoutesKeepTheSmallBody() {
        val (_, port) = server({ _, _, _, res -> res.json(200, "{}") })
        val small = connect(port).apply { head(5, path = "/small"); getOutputStream().write("hello".toByteArray()) }
        assertTrue(small.answer().endsWith("""{"n":5}"""))
        assertEquals(413, connect(port).apply { head(64 * 1024 + 1, path = "/small") }.answer().code())
        assertEquals(413, connect(port).apply { head(TWO_GB, path = "/nothing") }.answer().code())
        assertEquals(411, connect(port).apply { head(null, path = "/small") }.answer().code())
    }

    @Test fun handlerErrors() {
        val (_, port) = server({ req, _, body, res ->
            when (req.query["name"]) {
                "boom" -> throw IllegalStateException("boom")
                "io" -> throw IOException("io")
                "late" -> { res.json(200, "{}"); throw IllegalStateException("late") }
                else -> body.read()
            }
        })
        fun ask(name: String) = connect(port).run { head(100_064, path = "/up?name=$name"); send(100_000); answer().code() }
        assertEquals(500, ask("boom"))
        assertEquals(0, ask("io"))
        assertEquals(200, ask("late"))
        assertEquals(204, ask("none"))
    }

    // ------------------------------------------------------------------ limits

    private class Gate : StreamHandler {
        val inside = AtomicInteger()
        val open = CountDownLatch(1)
        override fun handle(req: HttpRequest, length: Long, body: InputStream, res: HttpResponder) {
            inside.incrementAndGet()
            open.await(20, TimeUnit.SECONDS)
            res.json(200, "{}")
        }
    }

    @Test fun twoPerAddressThenBusy() {
        val g = Gate()
        val (_, port) = server(g)
        val two = List(2) { connect(port).apply { head(64); getOutputStream().write(ByteArray(64)) } }
        waitFor("two inside") { g.inside.get() == 2 }
        val a = connect(port).apply { head(1_000_064); send(1_000_000) }.answer()
        assertEquals(a, 503, a.code())
        assertTrue(a, a.contains(""""reason":"busy""""))
        assertEquals("the other routes still answer", 200, connect(port).apply {
            getOutputStream().write("GET /ok HTTP/1.1\r\n\r\n".toByteArray())
        }.answer().code())
        g.open.countDown()
        two.forEach { assertEquals(200, it.answer().code()) }
        assertEquals(200, connect(port).apply { head(64); getOutputStream().write(ByteArray(64)) }.answer().code())
    }

    @Test fun fourInAll() {
        val g = Gate()
        val (_, port) = server(g, StreamLimits(perAddress = 10))
        val four = List(4) { connect(port).apply { head(64); getOutputStream().write(ByteArray(64)) } }
        waitFor("four inside") { g.inside.get() == 4 }
        assertEquals(503, connect(port).apply { head(64); getOutputStream().write(ByteArray(64)) }.answer().code())
        g.open.countDown()
        four.forEach { assertEquals(200, it.answer().code()) }
    }

    /** Addresses are counted apart (127.0.0.0/8 is all loopback on Linux; elsewhere only the first half is checked). */
    @Test fun twoAddressesDontShareTheirTwo() {
        val g = Gate()
        val (_, port) = server(g)
        fun from(host: String) = Socket().also {
            sockets += it
            it.bind(InetSocketAddress(host, 0))
            it.connect(InetSocketAddress("127.0.0.1", port), 5_000)
            it.soTimeout = 30_000
            it.head(64)
            it.getOutputStream().write(ByteArray(64))
        }
        val a = List(2) { from("127.0.0.1") }
        waitFor("two inside") { g.inside.get() == 2 }
        val b = try { List(2) { from("127.0.0.2") } } catch (e: IOException) { return g.open.countDown() }
        waitFor("four inside") { g.inside.get() == 4 }
        assertEquals("the fifth, from a third address", 503, from("127.0.0.3").answer().code())
        g.open.countDown()
        (a + b).forEach { assertEquals(200, it.answer().code()) }
    }

    /** The slot is free as soon as the sender has its answer: two workers in a row are never told "busy". */
    @Test fun nextUploadRightAfterTheAnswerIsNeverBusy() {
        val r = HashingReceiver()
        val (_, port) = server(r)
        val pool = Executors.newFixedThreadPool(2)
        val codes = List(2) {
            pool.submit<List<Int>> { List(300) { connect(port).use { c -> c.head(100 + 64); c.send(100); c.answer().code() } } }
        }.flatMap { it.get(60, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(List(600) { 200 }, codes)
        assertEquals(600, r.placed.size)
    }

    @Test fun queryAllKeepsEveryValueInOrder() {
        assertEquals(listOf("root" to "T", "p" to "a b", "p" to "", "p" to "c&d", "x" to "", "p" to "%zz"),
            MiniHttpServer.parseQueryAll("root=T&p=a+b&p=&p=c%26d&&x&p=%zz"))
        assertEquals(emptyList<Pair<String, String>>(), MiniHttpServer.parseQueryAll(""))
        val (s, port) = server({ _, _, _, res -> res.json(200, "{}") })
        assertEquals(0, s.activeConnections)
        connect(port).close()
    }
}
