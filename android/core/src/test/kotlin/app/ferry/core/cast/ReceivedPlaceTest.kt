package app.ferry.core.cast

import app.ferry.core.FerryJson
import app.ferry.core.files.FreeNames
import app.ferry.core.fs.FsHttp
import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.FsRoutes
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.IncomingFile
import app.ferry.core.fs.Placed
import app.ferry.core.fs.RecvEvent
import app.ferry.core.fs.ShareEvents
import app.ferry.core.fs.ShareGate
import app.ferry.core.fs.Work
import app.ferry.core.http.HttpRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ControlResult
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.core.model.PcInfo
import app.ferry.core.model.TvStateV2
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.random.Random

/** 2.3 Ph53 (rule 0): the TV's receiver, the cases of `ReceiverContractTest` against `files/received/`, and its place for others. */
class ReceivedPlaceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir by lazy { File(tmp.root, "received") }
    private var space = Long.MAX_VALUE / 2
    private val told = Collections.synchronizedList(mutableListOf<String>())
    private val place by lazy { ReceivedPlace(dir, { space }) { m, f -> told += "${m.fromName}: ${f.name}" } }
    private val old = 1_551_789_296_000L

    private fun incoming(name: String, size: Long, mtime: Long? = old) = IncomingFile(name, size, mtime, null, "Mia's phone", "phone")
    private fun send(name: String, b: ByteArray, mtime: Long? = old): Placed {
        val m = incoming(name, b.size.toLong(), mtime)
        assertNull(place.check(m))
        val i = place.begin(m)
        i.write(b, b.size / 2)
        i.write(b.copyOfRange(b.size / 2, b.size), b.size - b.size / 2)
        return i.commit(FreeNames.sha256(b.inputStream()))
    }

    private fun assertHolds(want: Map<String, ByteArray>) {
        val got = dir.listFiles().orEmpty().associateBy { it.name }
        assertEquals("nothing else, nothing half", want.keys.sorted(), got.keys.sorted())
        for ((n, b) in want) assertArrayEquals(n, b, got.getValue(n).readBytes())
    }

    @Test fun nameContentAndDate() {
        val b = Random(1).nextBytes(50_000)
        assertEquals(Placed("saved", "photo.jpg", true), send("photo.jpg", b))
        assertEquals(old, File(dir, "photo.jpg").lastModified())
        assertEquals(Placed("saved", "undated.txt", true), send("undated.txt", b, null))
        assertEquals(listOf("Mia's phone: photo.jpg", "Mia's phone: undated.txt"), told)
    }

    @Test fun sameContentOnceOtherContentBesideIt() {
        val (x, y) = Random(1).nextBytes(30_000) to Random(2).nextBytes(30_000)
        assertEquals("saved", send("a.jpg", x).result)
        assertEquals(Placed("skipped", "a.jpg", true), send("a.jpg", x))
        assertEquals(Placed("renamed", "a (1).jpg", true), send("a.jpg", y))
        assertEquals("found under its new name", Placed("skipped", "a (1).jpg", true), send("a.jpg", y))
        assertHolds(mapOf("a.jpg" to x, "a (1).jpg" to y))
        assertEquals("told once each", 2, told.size)
    }

    @Test fun twentyAtOnceNothingMixedAlsoWithCopiesOf22() {
        val bodies = (1..20).map { Random(it).nextBytes(100_000 + it) }
        val placed = Collections.synchronizedMap(HashMap<Int, String>())
        val go = CountDownLatch(1)
        val threads = bodies.indices.map { i ->
            Thread {
                go.await()
                placed[i] = if (i % 4 != 0) send("b.txt", bodies[i]).name else {
                    val sha = FreeNames.sha256(bodies[i].inputStream())
                    val r = ReceivedFiles.receive({ url, _ -> app.ferry.core.setup.Got(200, url, bodies[i].inputStream(), bodies[i].size.toLong()) { if (it == CastFile.HASH_HEADER) sha else null } }, "http://x", "b.txt", dir)
                    (r as ReceivedFiles.Result.Ok).file.name
                }
            }.apply { start() }
        }
        go.countDown()
        threads.forEach { it.join() }
        assertEquals(20, placed.values.toSet().size)
        assertHolds(placed.entries.associate { (i, n) -> n to bodies[i] })
    }

    @Test fun fortyOfOneName() {
        val want = (1..40).associate { i -> Random(i).nextBytes(500).let { send("c.txt", it).name to it } }
        assertEquals(40, want.size)
        assertHolds(want)
    }

    @Test fun aCutFileLeavesNothing() {
        val i = place.begin(incoming("d.jpg", 200_000))
        i.write(ByteArray(100_000), 100_000)
        assertTrue("nobody sees it while it arrives", place.list(emptyList(), FsSort.Name, 0, 500).entries.isEmpty())
        i.abort()
        assertHolds(emptyMap())
    }

    @Test fun tooBigAndFull() {
        assertEquals(413 to "too_big", place.check(incoming("e.mkv", ReceivedFiles.MAX_BYTES + 1))!!.let { it.status to it.reason })
        space = ReceivedFiles.SPARE_BYTES + 1_000
        assertNull(place.check(incoming("e.jpg", 1_000)))
        assertEquals(507 to "disk_full", place.check(incoming("e.jpg", 1_001))!!.let { it.status to it.reason })
    }

    @Test fun onlyWhatIsListedCanBeOpened() {
        val b = byteArrayOf(1, 2, 3)
        send("a.txt", b)
        send("b.apk", b)
        File(dir, ".hidden").writeText("x")
        File(dir, ".copy-1.part").writeText("x")
        File(dir, "folder").mkdirs()
        File(dir, "folder/in.txt").writeText("x")
        File(tmp.root, "secret.txt").writeText("x")
        val l = place.list(emptyList(), FsSort.Name, 0, 500)
        assertEquals(listOf("a.txt", "b.apk"), l.entries.map { it.name })
        assertEquals(listOf("Copied to this TV"), l.path)
        assertEquals(1, place.list(emptyList(), FsSort.Date, 1, 1).entries.size)
        assertArrayEquals(b, place.open(listOf("a.txt")).source.openAt(0).use { it.readBytes() })
        for (bad in listOf(emptyList(), listOf(".hidden"), listOf(".copy-1.part"), listOf("folder"), listOf("folder", "in.txt"), listOf("..", "secret.txt"), listOf("../secret.txt"), listOf("A.TXT"), listOf("none"))) {
            try {
                place.open(bad)
                fail("$bad was opened")
            } catch (e: FsRefused) {
                assertEquals("$bad", 404, e.status)
            }
        }
        try { place.list(listOf("folder"), FsSort.Name, 0, 500); fail() } catch (e: FsRefused) { assertEquals(404, e.status) }
    }

    // ------------------------------------------------------------------ on the TV's own server

    private val quiet = object : ShareGate, ShareEvents {
        override fun allow(req: HttpRequest, what: Work) = true
        override fun used(ip: String) {}
        override fun recv(e: RecvEvent) { e.error?.let { told += "error $it" } }
        override fun serving(n: Int) {}
    }

    private val sink = object : CastSink {
        override fun onCast(req: CastRequest, fromIp: String): Boolean = error("not in front")
        override fun onControl(c: ControlRequest): ControlResult = error("not in front")
        override fun state() = TvStateV2(screen = TvStateV2.SCREEN_HOME)
    }

    private fun <T> onTv(block: (Int) -> T): T {
        val routes = FsRoutes({ PcInfo("ferry", 2, "2.3.0", "Kitchen TV", "tv", id = "0123456789abcdef") }, { listOf(place) }, { null }, place, quiet, quiet)
        return CastReceiverServer(sink, 0, inFront = { false }, routes = routes).use { block(it.start()) }
    }

    private fun upload(port: Int, name: String, b: ByteArray, sha: String = FreeNames.sha256(b.inputStream()), to: String = "0123456789abcdef", cutAt: Int? = null): FsHttp.Reply? {
        val whole = b + sha.toByteArray()
        val head = FsHttp.request("POST", "/api/v1/upload?name=$name&size=${b.size}&mtime=$old", listOf("X-Ferry-Sha256" to "trailer", "X-Ferry-To" to to, "Content-Length" to "${whole.size}"))
        return FsHttp.raw(port, head + (if (cutAt == null) whole else whole.copyOf(cutAt)), end = cutAt != null)
    }

    /** In standby (Ferry not on the screen) it takes and shows files; a cast or a key press is refused there as in 2.2. */
    @Test fun inStandbyItReceivesButPlaysNothing() = onTv { port ->
        val b = Random(3).nextBytes(100_000)
        assertEquals(200, upload(port, "a.jpg", b)!!.code)
        assertTrue(FsHttp.get(port, "/api/v1/info").text.contains("\"device_type\":\"tv\""))
        assertTrue(FsHttp.get(port, "/api/v1/fs/roots").text.contains("\"received\""))
        assertTrue(FsHttp.get(port, "/api/v1/fs/list?root=received").text.contains("a.jpg"))
        assertArrayEquals(b, FsHttp.get(port, "/api/v1/fs/file?root=received&p=a.jpg").body)
        val request = CastRequest(CastRequest.PHOTOS, "x", 5_000, 0, listOf(CastItem("http://192.168.1.5:1/a", "a", "image/jpeg", 1)))
        val cast = FerryJson.encodeToString(CastRequest.serializer(), request).toByteArray()
        assertEquals(409, FsHttp.raw(port, FsHttp.request("POST", "/api/v1/cast", listOf("Content-Type" to "application/json", "Content-Length" to "${cast.size}"), cast))!!.code)
        assertHolds(mapOf("a.jpg" to b))
    }

    @Test fun damagedCutWrongOrTooBigKeepsNothing() = onTv { port ->
        val b = Random(4).nextBytes(100_000)
        val sha = FreeNames.sha256(b.inputStream())
        assertEquals(422, upload(port, "f.jpg", b.copyOf().also { it[50_000] = (it[50_000] + 1).toByte() }, sha)!!.code)
        assertNull("cut in the middle", upload(port, "f.jpg", b, cutAt = 60_000)?.takeIf { it.code == 200 })
        assertEquals("another TV was meant", 409, upload(port, "f.jpg", b, to = "ffffffffffffffff")!!.code)
        val head = FsHttp.request("POST", "/api/v1/upload?name=big.mkv&size=${ReceivedFiles.MAX_BYTES + 1}", listOf("X-Ferry-Sha256" to "trailer", "Content-Length" to "${ReceivedFiles.MAX_BYTES + 65}"))
        assertEquals("asked before the first byte", 413, FsHttp.raw(port, head, end = true)!!.code)
        space = 1_000
        assertEquals(507, upload(port, "f.jpg", b)!!.code)
        val end = System.currentTimeMillis() + 10_000
        while (dir.listFiles().orEmpty().isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(20)
        assertHolds(emptyMap())
        assertTrue("$told", told.contains("error hash") && told.contains("error too_big") && told.contains("error full"))
    }
}
