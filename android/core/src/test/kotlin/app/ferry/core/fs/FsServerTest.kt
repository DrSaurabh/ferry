package app.ferry.core.fs

import app.ferry.core.http.MiniHttpConfig
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.http.StreamLimits
import app.ferry.core.sha256
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** 2.3 Ph44 (design §2.3, rule 0): `FsRoutes` with places in memory: the order of the checks, the codes, nothing mixed. */
class FsServerTest {
    private val servers = mutableListOf<MiniHttpServer>()
    private val log = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val m = FsMemory()

    @After fun tearDown() = servers.forEach { it.close() }

    private fun start(limits: StreamLimits = StreamLimits(), device: FsMemory = m): Int {
        val s = MiniHttpServer(0, MiniHttpConfig(maxConnections = 40, stream = limits), log = { log += it })
        servers += s
        device.routes.install(s)
        return s.start()
    }

    private fun upload(
        name: String, body: ByteArray, vararg headers: Pair<String, String>, size: Any = body.size, extra: String = "",
        trailer: String? = sha256(body),
    ): ByteArray {
        val all = body + (trailer ?: "").toByteArray()
        val h = listOf("Content-Length" to "${all.size}") + (if (trailer != null) listOf("X-Ferry-Sha256" to "trailer") else emptyList()) + headers
        return FsHttp.request("POST", "/api/v1/upload?name=$name&size=$size$extra", h, all)
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val t0 = System.nanoTime()
        while (!cond()) {
            if (System.nanoTime() - t0 > 10_000_000_000) throw AssertionError("timed out: $what")
            Thread.sleep(10)
        }
    }

    private fun reasonOf(r: FsHttp.Reply?) = Regex("\"reason\":\"([a-z_]+)\"").find(r!!.text)?.groupValues?.get(1)

    // ------------------------------------------------------------------ receiving

    @Test fun aFileArrives() {
        val port = start()
        val b = Random(1).nextBytes(300_000)
        val r = FsHttp.raw(port, upload("IMG%201.jpg", b, "X-Ferry-Batch" to "ab12;3;12", "X-Ferry-Device" to "Mia%27s%20ph%C3%B6ne+%E2%80%AE",
            "X-Ferry-Device-Type" to "phone", extra = "&mtime=1700000000000"))!!
        assertEquals(200, r.code)
        assertEquals("""{"result":"saved","saved_as":"IMG 1.jpg","bytes":300000,"verified":true,"date_kept":true}""", r.text)
        assertArrayEquals(b, m.inbox.files["IMG 1.jpg"])
        val f = IncomingFile("IMG 1.jpg", 300_000, 1_700_000_000_000, "ab12;3;12", "Mia's phöne+", "phone")
        assertEquals(f, m.inbox.seen.single())
        assertEquals(RecvEvent(f, 0, null, null), m.recv.first())
        assertEquals(RecvEvent(f, 300_000, Placed("saved", "IMG 1.jpg", true), null), m.recv.last())
        assertEquals(listOf(Work.Upload), m.asked.toList())
        assertEquals(setOf("127.0.0.1"), m.users)
        waitFor("none running") { m.serving.toList() == listOf(1, 0) }
    }

    @Test fun odditiesOfTheHeadersAreOnlyLeftOut() {
        val port = start()
        val r = FsHttp.raw(port, upload("a.txt", ByteArray(3), "X-Ferry-Batch" to "no batch", "X-Ferry-Device" to "%zz",
            "X-Ferry-Device-Type" to "toaster", extra = "&mtime=soon"))!!
        assertEquals(200, r.code)
        assertEquals(IncomingFile("a.txt", 3, null, null, "%zz", ""), m.inbox.seen.single())
        assertTrue(r.text, r.text.contains(""""date_kept":false"""))
    }

    @Test fun withoutTrailerNothingBegins() {
        val port = start()
        val r = FsHttp.raw(port, upload("a.txt", ByteArray(100), trailer = null))
        assertEquals(400, r!!.code)
        assertEquals("bad_request", reasonOf(r))
        for (raw in listOf(upload("a.txt", ByteArray(100), size = 99), upload("a.txt", ByteArray(100), size = "x"), upload("", ByteArray(100)),
            upload("a.txt", ByteArray(100), size = -1), upload("a.txt", ByteArray(100), size = "9223372036854775807"),
            FsHttp.request("POST", "/api/v1/upload", listOf("Content-Length" to "0", "X-Ferry-Sha256" to "trailer"))))
            assertEquals("bad_request", reasonOf(FsHttp.raw(port, raw)))
        assertEquals(0, m.inbox.seen.size)
        assertEquals(0, m.inbox.begun.get())
    }

    @Test fun aWrongTrailerIsRefusedAndAborted() {
        val port = start()
        val b = Random(2).nextBytes(200_000)
        val r = FsHttp.raw(port, upload("a.bin", b, trailer = sha256(b).reversed()))
        assertEquals(422, r!!.code)
        assertEquals("hash_mismatch", reasonOf(r))
        assertEquals("upper case isn't what senders write", 422, FsHttp.raw(port, upload("a.bin", b, trailer = sha256(b).uppercase()))!!.code)
        assertEquals(2, m.inbox.aborted.get())
        assertEquals(0, m.inbox.files.size)
        assertEquals("hash", m.recv.last().error)
    }

    @Test fun anyPlaceIsRefused() {
        val port = start()
        for (extra in listOf("&root=files", "&root=", "&p=x", "&root=files&p=x")) {
            val r = FsHttp.raw(port, upload("a.txt", ByteArray(5), extra = extra))
            assertEquals(409, r!!.code)
            assertEquals("bad_destination", reasonOf(r))
        }
        assertEquals(0, m.inbox.seen.size)
    }

    /** Rule 0: the head alone gets the answer, so not a byte of the file was needed for it. */
    @Test fun forAnotherDeviceIsRefusedBeforeAByteIsRead() {
        val port = start()
        val head = FsHttp.request("POST", "/api/v1/upload?name=a.txt&size=1000000", listOf("Content-Length" to "1000064",
            "X-Ferry-Sha256" to "trailer", "X-Ferry-To" to "fedcba9876543210"))
        val r = FsHttp.raw(port, head)
        assertEquals(409, r!!.code)
        assertEquals("wrong_device", reasonOf(r))
        assertEquals("before the trailer is looked at", "wrong_device",
            reasonOf(FsHttp.raw(port, upload("a.txt", ByteArray(9), "X-Ferry-To" to "0123456789ABCDEF", trailer = null))))
        assertEquals(0, m.inbox.seen.size)
        assertEquals(200, FsHttp.raw(port, upload("a.txt", ByteArray(9), "X-Ferry-To" to "0123456789abcdef"))!!.code)
        val noId = FsMemory(id = null)
        assertEquals("wrong_device", reasonOf(FsHttp.raw(start(device = noId), upload("a.txt", ByteArray(9), "X-Ferry-To" to "0123456789abcdef"))))
    }

    @Test fun closedComesFirst() {
        val port = start()
        m.open = false
        for (t in listOf("info", "fs/roots", "fs/list?root=files", "fs/file?root=files&p=x", "fs/hash?root=files&p=x", "fs/thumb?root=files&p=x")) {
            val r = FsHttp.get(port, "/api/v1/$t")
            assertEquals(t, 503, r.code)
            assertEquals("closed", reasonOf(r))
        }
        assertEquals("closed", reasonOf(FsHttp.raw(port, upload("a.txt", ByteArray(5), "X-Ferry-To" to "fedcba9876543210"))))
        assertEquals(listOf(Work.Info, Work.List, Work.List, Work.Read, Work.Read, Work.List, Work.Upload), m.asked.toList())
        assertEquals(emptySet<String>(), m.users)
        assertEquals(0, m.inbox.seen.size)
    }

    @Test fun theReceiverMayRefuseBeforeTheFirstByte() {
        val port = start()
        for ((status, reason, told) in listOf(Triple(507, "disk_full", "full"), Triple(413, "too_big", "too_big"), Triple(403, "no_access", "no_access"))) {
            m.inbox.refuse = FsRefused(status, reason)
            val r = FsHttp.raw(port, upload("a.txt", ByteArray(1_000_000)))
            assertEquals(status, r!!.code)
            assertEquals(reason, reasonOf(r))
            assertEquals(told, m.recv.last().error)
        }
        assertEquals(0, m.inbox.begun.get())
    }

    /** Whatever fails after `begin` → abort once, an answer, nothing kept, and the next file arrives. */
    @Test fun aFailingReceiverIsAnAnswer() {
        val port = start()
        val b = Random(3).nextBytes(500_000)
        val fails = listOf<Triple<() -> Unit, Int, String>>(
            Triple({ throw IOException("write failed: ENOSPC (No space left on device)") }, 507, "disk_full"),
            Triple({ throw IOException("/storage/emulated/0/secret name.pdf") }, 500, "not_saved"),
            Triple({ throw IllegalStateException("secret name.pdf") }, 500, "not_saved"),
            Triple({ throw SecurityException("no") }, 403, "no_access"),
            Triple({ throw FsRefused(507, "disk_full") }, 507, "disk_full"),
        )
        for ((i, f) in fails.withIndex()) {
            for (at in listOf("write", "commit", "begin")) {
                m.inbox.onWrite = { if (at == "write" && it > 200_000) f.first() }
                m.inbox.onCommit = { if (at == "commit") f.first() }
                m.inbox.onBegin = { if (at == "begin") f.first() }
                val before = m.inbox.aborted.get()
                val r = FsHttp.raw(port, upload("a.bin", b))
                assertEquals("$i $at $r", f.second, r!!.code)
                assertEquals(f.third, reasonOf(r))
                assertTrue("$r", !r.text.contains("secret"))
                assertEquals("$i $at", before + (if (at == "begin") 0 else 1), m.inbox.aborted.get())
            }
        }
        m.inbox.onWrite = {}
        m.inbox.onCommit = {}
        m.inbox.onBegin = {}
        assertEquals(0, m.inbox.files.size)
        assertEquals(200, FsHttp.raw(port, upload("a.bin", b))!!.code)
        assertEquals("nothing for the server to log", emptyList<String>(), log.filter { "handler" in it })
    }

    @Test fun aCutConnectionAborts() {
        val port = start()
        val whole = upload("a.bin", ByteArray(400_000))
        val headEnd = whole.size - 400_064
        for (keep in listOf(headEnd, headEnd + 1, headEnd + 200_000, headEnd + 400_000, whole.size - 1)) {
            val before = m.inbox.aborted.get()
            assertNull("$keep", FsHttp.raw(port, whole.copyOf(keep), end = true))
            waitFor("abort") { m.inbox.aborted.get() == before + 1 }
            waitFor("told") { m.recv.lastOrNull()?.error == "cut" }
        }
        assertEquals(0, m.inbox.files.size)
    }

    /** Rule 0, clause 4: 20 at once, 10 names twice with different content: every file is whole, none is another's. */
    @Test fun twentyAtOnceNothingMixed() {
        val port = start()
        val files = List(20) { i -> "f${i % 10}.bin" to Random(100 + i).nextBytes(1_500_000 + i * 1_000) }
        val pool = Executors.newFixedThreadPool(20)
        val go = CountDownLatch(1)
        val busy = java.util.concurrent.atomic.AtomicInteger()
        val saved = files.map { (name, b) ->
            pool.submit<String> {
                go.await()
                while (true) {
                    val r = FsHttp.raw(port, upload(name, b))!!
                    if (r.code == 503) {
                        assertEquals("busy", reasonOf(r))
                        busy.incrementAndGet()
                        Thread.sleep(30)
                        continue
                    }
                    assertEquals("$r", 200, r.code)
                    return@submit Regex("\"saved_as\":\"([^\"]+)\"").find(r.text)!!.groupValues[1]
                }
                @Suppress("UNREACHABLE_CODE") ""
            }
        }
        go.countDown()
        val names = saved.map { it.get(60, TimeUnit.SECONDS) }
        pool.shutdown()
        println("FERRY_NOTE 20 uploads at once: told busy ${busy.get()} times")
        assertTrue("the limit of 2 per address was reached", busy.get() > 0)
        assertEquals(20, names.toSet().size)
        assertEquals(names.toSet(), m.inbox.files.keys.toSet())
        for ((i, n) in names.withIndex()) assertArrayEquals(n, files[i].second, m.inbox.files[n])
        assertEquals(0, m.inbox.aborted.get())
        waitFor("none running") { m.serving.last() == 0 }
        assertEquals("never more than two at once", 2, m.inbox.most.get())
    }

    @Test fun withoutReceiverThereIsNoUpload() {
        val s = MiniHttpServer(0)
        servers += s
        FsRoutes({ m.info }, { listOf(m.source) }, { null }, null, m, m).install(s)
        val port = s.start()
        assertEquals(404, FsHttp.raw(port, upload("a.txt", ByteArray(5)))!!.code)
        assertEquals(200, FsHttp.get(port, "/api/v1/info").code)
    }

    /** The sender is gone when the answer goes out: the file is placed and stays, it isn't aborted. */
    @Test fun aFileWhoseAnswerGetsLostStays() {
        val port = start()
        val b = ByteArray(1_000) { 7 }
        val inCommit = CountDownLatch(1)
        val gone = CountDownLatch(1)
        m.inbox.onCommit = { inCommit.countDown(); gone.await(10, TimeUnit.SECONDS) }
        val s = Socket()
        s.connect(InetSocketAddress("127.0.0.1", port))
        s.getOutputStream().write(upload("a.bin", b))
        inCommit.await(10, TimeUnit.SECONDS)
        s.setSoLinger(true, 0)
        s.close()
        gone.countDown()
        waitFor("placed") { m.recv.lastOrNull()?.placed != null && m.serving.last() == 0 }
        assertArrayEquals(b, m.inbox.files["a.bin"])
        assertEquals(0, m.inbox.aborted.get())
        assertEquals(0, m.recv.count { it.error != null })
        assertTrue("sent again: known", FsHttp.raw(port, upload("a.bin", b))!!.text.contains("skipped"))
    }

    // ------------------------------------------------------------------ looking

    @Test fun listAndRoots() {
        repeat(1_200) { m.source.files[listOf("many", "f%04d.jpg".format(it))] = ByteArray(it) }
        val port = start()
        assertEquals("""{"roots":[{"id":"files","label":"Files","kind":"link"}]}""", FsHttp.get(port, "/api/v1/fs/roots").text)
        m.note = "own_files_only"
        assertTrue(FsHttp.get(port, "/api/v1/fs/roots").text.endsWith(""","note":"own_files_only"}"""))
        val r = FsHttp.get(port, "/api/v1/fs/list?root=files&p=many&offset=-5&limit=100000&sort=date")
        assertEquals(500, m.source.lastLimit)
        assertTrue(r.text, r.text.startsWith("""{"path":["Files","many"],"entries":[{"name":"f0000.jpg","kind":"other","size":0,"""))
        assertTrue("no empty key or note is sent", !r.text.contains("\"key\"") && !r.text.contains("\"note\""))
        FsHttp.get(port, "/api/v1/fs/list?root=files&p=many&limit=0")
        assertEquals(1, m.source.lastLimit)
        assertEquals(404, FsHttp.get(port, "/api/v1/fs/listing?root=files").code)
        assertEquals(404, FsHttp.get(port, "/api/v1/infos").code)
        assertEquals(404, FsHttp.raw(port, FsHttp.request("POST", "/api/v1/uploads", listOf("Content-Length" to "0")))!!.code)
    }

    @Test fun fileWithRangesAndHeaders() {
        val b = Random(4).nextBytes(100_000)
        m.source.files[listOf("page.html")] = b
        val port = start()
        val r = FsHttp.get(port, "/api/v1/fs/file?root=files&p=page.html")
        assertArrayEquals(b, r.body)
        assertEquals("application/octet-stream", r.headers["content-type"])
        assertEquals("nosniff", r.headers["x-content-type-options"])
        assertEquals("sandbox", r.headers["content-security-policy"])
        val etag = r.headers.getValue("etag")
        val part = FsHttp.get(port, "/api/v1/fs/file?root=files&p=page.html", "Range" to "bytes=5-9", "If-Range" to etag)
        assertEquals(206, part.code)
        assertArrayEquals(b.copyOfRange(5, 10), part.body)
        m.source.mtimeNs++
        assertEquals("changed since: whole", 200, FsHttp.get(port, "/api/v1/fs/file?root=files&p=page.html", "Range" to "bytes=5-9", "If-Range" to etag).code)
        val head = FsHttp.raw(port, FsHttp.request("HEAD", "/api/v1/fs/file?root=files&p=page.html"))!!
        assertEquals("100000", head.headers["content-length"])
        assertEquals(0, head.body.size)
    }

    /** Android tells only when a file is opened that it may not be read: still an answer, not half a file. */
    @Test fun aFileThatCantBeOpenedIsAnAnswer() {
        val port = start()
        m.source.files[listOf("a.txt")] = ByteArray(5)
        for ((e, code, reason) in listOf(Triple(SecurityException("secret"), 403, "no_access"), Triple(java.io.FileNotFoundException("secret"), 404, "not_found"),
            Triple(IllegalArgumentException("secret"), 500, "failed"))) {
            m.source.onOpen = { throw e }
            for (t in listOf("file", "hash")) {
                val r = FsHttp.get(port, "/api/v1/fs/$t?root=files&p=a.txt")
                assertEquals(code, r.code)
                assertEquals(reason, reasonOf(r))
                assertTrue(!r.text.contains("secret"))
            }
        }
        val late = object : app.ferry.core.http.RangeSource {
            override val length = 5L
            override val etag = "x"
            override fun openAt(offset: Long) = throw java.io.FileNotFoundException("EACCES")
        }
        val source = object : FsSource by m.source {
            override fun open(parts: List<String>) = FsFile("a.txt", 5, 1, "a", late)
        }
        val s = MiniHttpServer(0).also { servers += it }
        FsRoutes({ m.info }, { listOf(source) }, { null }, null, m, m).install(s)
        val p2 = s.start()
        assertEquals(404, FsHttp.get(p2, "/api/v1/fs/file?root=files&p=a.txt").code)
        assertEquals(404, FsHttp.get(p2, "/api/v1/fs/hash?root=files&p=a.txt").code)
    }

    @Test fun hashIsRememberedByKeySizeAndDate() {
        var reads = 0
        var bytes = "one".toByteArray()
        var size = 3L
        var mtime = 1L
        val source = object : FsSource by m.source {
            override fun open(parts: List<String>) = FsFile(parts.last(), size, mtime, parts.last(), object : app.ferry.core.http.RangeSource {
                override val length get() = size
                override val etag = "x"
                override fun openAt(offset: Long): java.io.InputStream { reads++; return bytes.inputStream() }
            })
        }
        val s = MiniHttpServer(0).also { servers += it }
        FsRoutes({ m.info }, { listOf(source) }, { null }, null, m, m).install(s)
        val port = s.start()
        fun ask(more: String = "", p: String = "a") = FsHttp.get(port, "/api/v1/fs/hash?root=files&p=$p$more")
        assertEquals("""{"sha256":"${sha256(bytes)}","size":3,"mtime_ns":1}""", ask().text)
        ask()
        assertEquals("the second one is remembered", 1, reads)
        bytes = "two".toByteArray() // changed, but size and date look the same: only fresh=1 may be trusted for deleting
        assertTrue(ask("&fresh=0").text.contains(sha256("one".toByteArray())))
        assertTrue(ask("&fresh=1").text.contains(sha256("two".toByteArray())))
        assertEquals(2, reads)
        assertTrue("and then remembered", ask().text.contains(sha256("two".toByteArray())))
        assertEquals(2, reads)
        mtime = 2
        ask()
        assertEquals(3, reads)
        size = 4
        assertEquals("it has another length than it says", 404, ask().code)
        size = 3
        repeat(200) { ask(p = "n$it") }
        val before = reads
        ask()
        assertEquals("200 others later it is read again", before + 1, reads)
    }

    @Test fun thumbs() {
        m.source.files[listOf("a.jpg")] = ByteArray(9)
        val port = start()
        val r = FsHttp.get(port, "/api/v1/fs/thumb?root=files&p=a.jpg&size=320")
        assertEquals("image/jpeg", r.headers["content-type"])
        assertEquals(40, r.body[2].toInt())
        assertEquals("at most 512", 64, FsHttp.get(port, "/api/v1/fs/thumb?root=files&p=a.jpg&size=99999").body[2].toInt())
        assertEquals(400, FsHttp.get(port, "/api/v1/fs/thumb?root=files&p=a.jpg&size=big").code)
        assertEquals(404, FsHttp.get(port, "/api/v1/fs/thumb?root=files&p=b.txt").code)
    }

    @Test fun placesThatNoSourceEverSees() {
        val port = start()
        m.source.onOpen = { throw AssertionError("asked") }
        for (p in listOf("..", ".", "a/b", "a%5Cb", "%00", "a%0Ab", "x".repeat(256), ".hidden", "", "%2F"))
            assertTrue(p, FsHttp.get(port, "/api/v1/fs/file?root=files&p=$p").code in listOf(400, 404))
        assertEquals("path_too_long", reasonOf(FsHttp.get(port, "/api/v1/fs/file?root=files" + "&p=x".repeat(65))))
        assertEquals("path_too_long", reasonOf(FsHttp.get(port, "/api/v1/fs/file?root=files" + ("&p=" + "x".repeat(200)).repeat(6))))
        m.source.onOpen = {}
        assertEquals("a part that can't be decoded isn't dropped", 404, FsHttp.get(port, "/api/v1/fs/list?root=files&p=%zz").code)
    }
}
