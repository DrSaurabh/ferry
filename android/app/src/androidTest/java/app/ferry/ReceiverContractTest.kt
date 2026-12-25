package app.ferry

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.files.FreeNames
import app.ferry.core.fs.FsRoutes
import app.ferry.core.fs.IncomingFile
import app.ferry.core.fs.Placed
import app.ferry.core.fs.RecvEvent
import app.ferry.core.fs.ShareEvents
import app.ferry.core.fs.ShareGate
import app.ferry.core.fs.Work
import app.ferry.core.http.HttpRequest
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.model.PcInfo
import app.ferry.media.DownloadSinks
import app.ferry.media.DownloadSinks.Place
import app.ferry.probe.Probe
import app.ferry.share.PublicReceiver
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.random.Random

/**
 * 2.3 Ph46 (rule 0, clauses 1, 3, 4, 5; design §3.2): the phone's receiver on real storage, Android 7.1 to 16: nothing
 * replaced, nothing mixed, nothing half, dates kept. Up to Android 9 it is a receiver of its own (by path), from 10 on
 * MediaStore's.
 */
@RunWith(AndroidJUnit4::class)
class ReceiverContractTest {
    private val stamp = "rc" + System.currentTimeMillis() % 10_000_000
    private val receiver by lazy { PublicReceiver(Probe.context) }
    private val old = 1_551_789_296_000L // 2019-03-05

    @Before fun ready() {
        Probe.record("receiver", "sdk=${Build.VERSION.SDK_INT} may_write=${DownloadSinks.mayWrite(Probe.context)}")
        assertTrue("the storage permission is granted by the suite", DownloadSinks.mayWrite(Probe.context))
    }

    @After fun tidy() = Place.values().forEach { p -> PublicFolders.list(p).filter { it.name.contains(stamp) }.forEach { it.delete() } }

    /** This run's files, and whatever is still arriving (its name isn't the real one yet). */
    private fun mine(p: Place) = PublicFolders.list(p).filter { it.name.contains(stamp) || it.pending }
    private fun incoming(name: String, b: ByteArray, mtime: Long? = old) = IncomingFile(name, b.size.toLong(), mtime, null, "Test", "phone")

    private fun send(name: String, b: ByteArray, mtime: Long? = old): Placed {
        val m = incoming(name, b, mtime)
        assertNull(receiver.check(m))
        val i = receiver.begin(m)
        i.write(b, b.size / 2)
        i.write(b.copyOfRange(b.size / 2, b.size), b.size - b.size / 2)
        return i.commit(FreeNames.sha256(b.inputStream()))
    }

    private fun assertHolds(p: Place, want: Map<String, ByteArray>) {
        val got = mine(p)
        assertEquals(want.keys.sorted(), got.map { it.name }.sorted())
        assertFalse("nothing unfinished", got.any { it.pending })
        for (e in got) assertArrayEquals(e.name, want.getValue(e.name), e.bytes())
        if (Build.VERSION.SDK_INT < 29) assertEquals("nothing on its way", emptyList<String>(), PublicFolders.arriving())
    }

    @Test fun everyKindHasItsPlaceAndItsDate() {
        for ((name, place) in listOf("photo.jpg" to Place.Pictures, "film.mp4" to Place.Movies, "paper.pdf" to Place.Downloads,
            "program.exe" to Place.Downloads, "Ferry.apk" to Place.Downloads, "no ending" to Place.Downloads, "drawing.svg" to Place.Downloads)) {
            val n = "$stamp $name"
            val b = Random(name.length).nextBytes(50_000)
            val r = send(n, b)
            assertEquals(name, "saved", r.result)
            assertEquals(n, r.name)
            assertTrue("$name: date kept", r.dateKept)
            val e = mine(place).single { it.name == n }
            assertArrayEquals(name, b, e.bytes())
            // Android 10 gives a film it can't read no date in MediaStore; with a real one: SaveToPhoneTest
            if (place != Place.Movies || Build.VERSION.SDK_INT != 29) assertEquals("$name: date", old / 1000, e.dateS)
        }
        assertEquals("unknown to the sender: nothing is lost", true, send("$stamp undated.txt", byteArrayOf(1), null).dateKept)
    }

    @Test fun sameContentOnceOtherContentBesideIt() {
        for ((ending, place) in listOf("jpg" to Place.Pictures, "txt" to Place.Downloads)) {
            val n = "$stamp a.$ending"
            val (x, y) = Random(1).nextBytes(30_000) to Random(2).nextBytes(30_000)
            assertEquals(Placed("saved", n, true), send(n, x))
            assertEquals(Placed("skipped", n, true), send(n, x))
            val second = send(n, y)
            assertEquals("renamed", second.result)
            assertEquals("$stamp a (1).$ending", second.name)
            assertEquals("found under its new name, too", Placed("skipped", second.name, true), send(n, y))
            assertHolds(place, mapOf(n to x, second.name to y))
        }
    }

    @Test fun twentyAtOnceNothingMixed() {
        val n = "$stamp b.txt"
        val bodies = (1..20).map { Random(it).nextBytes(100_000 + it) }
        val placed = Collections.synchronizedMap(HashMap<Int, Placed>())
        val go = CountDownLatch(1)
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val threads = bodies.indices.map { i -> Thread { go.await(); runCatching { placed[i] = send(n, bodies[i]) }.onFailure { errors += it } }.apply { start() } }
        go.countDown()
        threads.forEach { it.join() }
        assertEquals("$errors", 0, errors.size)
        assertEquals(20, placed.values.map { it.name }.toSet().size)
        assertEquals(1, placed.values.count { it.result == "saved" })
        assertHolds(Place.Downloads, placed.entries.associate { (i, p) -> p.name to bodies[i] })
    }

    @Test fun fortyOfOneName() { // MediaStore gives up after 32
        val n = "$stamp c.txt"
        val want = LinkedHashMap<String, ByteArray>()
        for (i in 1..40) {
            val b = Random(i).nextBytes(500)
            want[send(n, b).name] = b
        }
        Probe.record("forty_names", want.keys.toList().takeLast(8))
        assertEquals(40, want.size)
        assertHolds(Place.Downloads, want)
        val (name, b) = want.entries.last()
        assertEquals(Placed("skipped", name, true), send(n, b))
    }

    @Test fun aCutFileLeavesNothing() {
        val b = Random(5).nextBytes(200_000)
        val i = receiver.begin(incoming("$stamp d.jpg", b))
        i.write(b, 100_000)
        i.abort()
        assertHolds(Place.Pictures, emptyMap())
    }

    /** The whole way over HTTP, with one byte changed on the way. */
    @Test fun aFlippedByteIsRefused() {
        val quiet = object : ShareGate, ShareEvents {
            override fun allow(req: HttpRequest, what: Work) = true
            override fun used(ip: String) {}
            override fun recv(e: RecvEvent) {}
            override fun serving(n: Int) {}
        }
        val routes = FsRoutes({ PcInfo("ferry", 2, "2.3", "T", "phone", id = "0123456789abcdef") }, { emptyList() }, { null }, receiver, quiet, quiet)
        MiniHttpServer(0).use { s ->
            routes.install(s)
            val port = s.start()
            val b = Random(6).nextBytes(300_000)
            val sha = FreeNames.sha256(b.inputStream())
            fun post(body: ByteArray): Pair<Int, String> {
                val r = Request.Builder().url("http://127.0.0.1:$port/api/v1/upload?name=$stamp%20e.jpg&size=${b.size}&mtime=$old")
                    .header("X-Ferry-Sha256", "trailer").post(okhttp3.RequestBody.create(null, body + sha.toByteArray())).build()
                return Probe.http.newCall(r).execute().use { it.code to it.body!!.string() }
            }
            val bad = post(b.copyOf().also { it[150_000] = (it[150_000] + 1).toByte() })
            assertEquals(bad.second, 422, bad.first)
            assertHolds(Place.Pictures, emptyMap())
            val good = post(b)
            assertEquals(good.second, 200, good.first)
            assertTrue(good.second, good.second.contains("\"date_kept\":true"))
            assertHolds(Place.Pictures, mapOf("$stamp e.jpg" to b))
        }
    }

    /** Android ended the process in the middle (Ph46: also between reserving a name and moving the file there). */
    @Test fun leftoversOfAnEndedProcess() {
        val b = Random(7).nextBytes(100_000)
        val kept = send("$stamp f.txt", b)
        receiver.begin(incoming("$stamp g.txt", b)).write(b, 50_000) // never ended
        if (Build.VERSION.SDK_INT < 29) {
            val own = File(Probe.context.getExternalFilesDir(null), "arriving")
            val empty = File(Place.Downloads.folder(), "$stamp h.txt").apply { createNewFile() }
            File(own, "x1.part").writeBytes(b)
            File(own, "x1.part.place").writeText(empty.path)
            val full = File(Place.Downloads.folder(), "$stamp i.txt").apply { writeBytes(b) } // moved, but the note was left
            File(own, "x2.part.place").writeText(full.path)
            val foreign = File(Place.Downloads.folder().parentFile, "$stamp-empty.txt").apply { createNewFile() }
            File(own, "x3.part.place").writeText(foreign.path)
            assertTrue(DownloadSinks.cleanupLeftovers(Probe.context) >= 2)
            assertTrue("outside Ferry's folders nothing is touched", foreign.isFile)
            foreign.delete()
            assertHolds(Place.Downloads, mapOf(kept.name to b, full.name to b))
        } else {
            assertEquals(1, mine(Place.Downloads).count { it.pending })
            assertTrue(DownloadSinks.cleanupLeftovers(Probe.context) >= 1)
            assertHolds(Place.Downloads, mapOf(kept.name to b))
        }
    }

    /** Save to phone keeps 2.2's rule: always a new file; but with its date now. */
    @Test fun saveToPhoneAlwaysMakesANewFile() {
        assumeTrue(DownloadSinks.mayWrite(Probe.context))
        val b = Random(8).nextBytes(10_000)
        val names = (1..2).map {
            val s = DownloadSinks.sink(Probe.context, "$stamp j.jpg", Place.Pictures, old)
            s.open().use { it.write(b) }
            s.commit().also { _ -> assertTrue("an address to open it by", s.openUri().startsWith("content://")) }
        }
        assertEquals(listOf("$stamp j.jpg", "$stamp j (1).jpg"), names)
        assertHolds(Place.Pictures, names.associateWith { b })
        assertTrue(mine(Place.Pictures).all { it.dateS == old / 1000 })
    }
}
