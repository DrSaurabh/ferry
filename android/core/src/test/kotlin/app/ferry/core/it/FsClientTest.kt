package app.ferry.core.it

import app.ferry.core.SystemClock
import app.ferry.core.download.DownloadQueue
import app.ferry.core.download.DownloadStatus
import app.ferry.core.download.FileSink
import app.ferry.core.fs.FsKind
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsRules
import app.ferry.core.fs.FsSort
import app.ferry.core.model.OutFile
import app.ferry.core.model.PcCaps
import app.ferry.core.net.FerryClient
import app.ferry.core.net.FerryException
import app.ferry.core.net.FerryHttp
import app.ferry.core.net.FsUrls
import app.ferry.core.sha256
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.UUID
import kotlin.random.Random

/**
 * 2.2 Ph27a (X1, X2, X5; plan §2.3): the phone's explorer calls against the real ferry.py with a generated test drive
 * "T" (`--fs-test-root`, CI-only). The tree lives in the module's build folder, not in the temp folder: on Windows
 * that is inside the profile's AppData, which Ferry refuses (B272).
 */
class FsClientTest {
    private val pcs = mutableListOf<FerryPcProcess>()
    private val scopes = mutableListOf<CoroutineScope>()
    private val tree = File("build/fs-it-" + UUID.randomUUID().toString().take(8)).absoluteFile
    private val out = File(tree.path + "-out")
    private val photo = Random(27).nextBytes(200_000)

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        pcs.forEach { it.close() }
        tree.deleteRecursively()
        out.deleteRecursively()
    }

    private fun start(): FerryClient {
        File(tree, "Photos/2024").mkdirs()
        File(tree, "Photos/2024/Beach 1.jpg").writeBytes(photo)
        File(tree, "Photos/2024/Beach 2.jpg").writeBytes(Random(28).nextBytes(1000))
        File(tree, "Photos/clip.mp4").writeBytes(ByteArray(3000))
        File(tree, "Documents").mkdirs()
        File(tree, "Documents/report é & 100%.pdf").writeBytes(ByteArray(500) { 7 })
        File(tree, "Documents/notes.txt").writeText("hello")
        File(tree, "Empty folder").mkdirs()
        File(tree, ".hidden-file.txt").writeText("never listed")
        val pc = FerryPcProcess.start(fsTestRoot = tree).also { pcs += it }
        return FerryClient(FerryHttp.newClient(null, "JVM fs test"), pc.base)
    }

    /** 2.3 Ph51 (design §6): the PC reads the shortcut, the phone gets a place or the reason. */
    @Test
    fun shortcutsLeadToAPlaceOrSayWhy() = runBlocking {
        val api = start()
        File(checkNotNull(System.getProperty("ferry.testdata")), "v2.3/lnk/file.lnk").copyTo(File(tree, "Documents/To notes.lnk")) // T:/Docs/notes.txt
        File(tree, "Documents/Page.url").writeText("[InternetShortcut]\r\nURL=http://example.invalid/\r\n")
        val docs = FsLoc("T", listOf("Documents"))
        assertEquals(setOf("Page", "To notes"), api.fsList(docs).entries.filter { it.isShortcut }.map { it.title }.toSet())
        suspend fun refused(name: String): String = try {
            "followed: ${api.fsShortcut(docs.child(name))}"
        } catch (e: FerryException.Shortcut) {
            e.reason
        }
        assertEquals("missing", refused("To notes.lnk"))
        assertEquals("web", refused("Page.url"))
        File(tree, "Docs").mkdirs()
        File(tree, "Docs/notes.txt").writeText("here")
        val t = api.fsShortcut(docs.child("To notes.lnk"))
        assertEquals(FsLoc("T", listOf("Docs", "notes.txt")), t.loc)
        assertEquals("text" to "notes.txt", t.kind to t.name)
    }

    @Test
    fun rootsListSearchHash() = runBlocking {
        val api = start()
        assertTrue(PcCaps.fs(api.info()))
        val roots = api.fsRoots().roots
        val t = roots.single { it.id == "T" }
        assertTrue(t.isDrive)
        assertTrue("$t", (t.free ?: 0) > 0)
        assertTrue(roots.map { it.id }.toString(), roots.any { it.id == "inbox" } && roots.any { it.id == "outbox" })

        val top = api.fsList(FsLoc("T"))
        assertEquals(listOf("T:"), top.path)
        // Dot names are hidden off Windows only (B265; Windows hides by the attribute, which Java can't set here).
        val dotHidden = !System.getProperty("os.name").startsWith("Windows")
        assertEquals(listOf("Documents", "Empty folder", "Photos"), top.entries.filter { it.isFolder }.map { it.name })
        if (dotHidden) assertEquals(3, top.entries.size)

        val photos = api.fsList(FsLoc("T", listOf("Photos")))
        assertEquals(listOf("2024", "clip.mp4"), photos.entries.map { it.name }) // folders first
        assertEquals(FsKind.VIDEO, photos.entries[1].kind)
        val y = api.fsList(FsLoc("T", listOf("Photos", "2024")), FsSort.Name)
        assertEquals(listOf("Beach 1.jpg", "Beach 2.jpg"), y.entries.map { it.name })
        assertEquals(FsKind.PHOTO, y.entries[0].kind)
        assertEquals(photo.size.toLong(), y.entries[0].size)
        assertTrue(FsRules.gridView(y.entries))
        assertEquals(2, api.fsList(FsLoc("T", listOf("Photos", "2024")), FsSort.Date, offset = 0, limit = 1).total)

        // names that need escaping go through the query intact
        val docs = api.fsList(FsLoc("T", listOf("Documents")))
        assertEquals(listOf("notes.txt", "report é & 100%.pdf"), docs.entries.map { it.name })
        assertFalse(FsRules.gridView(docs.entries))

        val hits = api.fsSearch(FsLoc("T"), "beach")
        assertEquals(listOf(listOf("Photos", "2024", "Beach 1.jpg"), listOf("Photos", "2024", "Beach 2.jpg")),
            hits.results.map { it.parts })
        assertFalse(hits.truncated)
        if (dotHidden) assertEquals(emptyList<String>(), api.fsSearch(FsLoc("T"), "hidden").results.map { it.name })

        val h = api.fsHash(FsLoc("T", listOf("Photos", "2024", "Beach 1.jpg")), 10_000)!!
        assertEquals(sha256(photo), h.sha256)
        assertEquals(photo.size.toLong(), h.size)

        // outside the root, a hidden name or a missing file: the same not-found answer
        for (bad in listOfNotNull(FsLoc("T", listOf("..", "x")), FsLoc("T", listOf(".hidden-file.txt")).takeIf { dotHidden }, FsLoc("T", listOf("nope")))) {
            try {
                api.fsList(bad)
                fail("listed $bad")
            } catch (e: FerryException.Http) {
                assertTrue("$bad → ${e.code}", e.code == 404 || e.code == 400)
            }
        }
    }

    @Test
    fun saveToPhoneIsVerified() {
        val api = start()
        val loc = FsLoc("T", listOf("Photos", "2024", "Beach 1.jpg"))
        val entry = runBlocking { api.fsList(loc.parent()!!) }.entries.first { it.name == "Beach 1.jpg" }
        assertEquals("/api/v1/fs/file?root=T&p=Photos&p=2024&p=Beach%201.jpg", FsUrls.path("api/v1/fs/file", loc))
        val log = Collections.synchronizedList(mutableListOf<String>())
        val events = Collections.synchronizedList(mutableListOf<String>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val q = DownloadQueue(scope, { api }, { null }, SystemClock, log = { log += it; println("[queue] $it") },
            event = { n, kv -> events += n + " " + kv.joinToString(" ") { "${it.first}=${it.second}" } })
        val file = OutFile(-1, entry.name, entry.size, entry.mtimeMs, entry.kind, api.fsFileUrl(loc))
        val target = File(out, entry.name)
        q.enqueue(file, DownloadQueue.Source.Fs(app.ferry.core.device.DeviceKey(pcs.last().testId, ""), loc)) { FileSink(target) }
        val end = runBlocking {
            withTimeout(60_000) {
                q.state.first { val s = it[-1]; s is DownloadStatus.Done || s is DownloadStatus.Failed }[-1]
            }
        }
        assertEquals(DownloadStatus.Done(entry.name, target.path), end)
        assertArrayEquals(photo, target.readBytes())
        assertEquals(listOf("verify dir=down result=ok size=${photo.size}"), events.toList())
        assertFalse(log.toString(), log.any { it.contains("not verified") })
    }

    /** 2.2 Ph27b (X3, M234, M206/M244(3)): New folder, upload/check-batch into it, refused program, missing folder. */
    @Test
    fun mkdirAndSendToFolder() = runBlocking {
        val api = start()
        assertTrue(PcCaps.dest(api.info()))
        val made = api.fsMkdir(FsLoc("T", listOf("Documents")), "3 Dec 2026")
        assertEquals(listOf("Documents", "3 Dec 2026"), made.parts)
        assertFalse(made.existed)
        assertTrue(api.fsMkdir(FsLoc("T", listOf("Documents")), "3 Dec 2026").existed)
        val dest = FsLoc("T", made.parts)
        val bytes = Random(31).nextBytes(5000)
        val check = api.checkBatch(listOf(app.ferry.core.model.CheckFile("IMG_9.jpg", bytes.size.toLong())), null, dest)
        assertTrue(check.ok)
        val reply = api.upload(app.ferry.core.itemOf(bytes, "IMG_9.jpg").copy(dest = dest), app.ferry.core.BytesSource(bytes).open()) {}
        assertEquals("saved", reply.result)
        assertArrayEquals(bytes, File(tree, "Documents/3 Dec 2026/IMG_9.jpg").readBytes())
        // the same name again in that folder: never overwritten (2.1 rules per folder)
        val other = Random(32).nextBytes(4000)
        val again = api.upload(app.ferry.core.itemOf(other, "IMG_9.jpg").copy(dest = dest), app.ferry.core.BytesSource(other).open()) {}
        assertEquals("renamed", again.result)
        assertArrayEquals(bytes, File(tree, "Documents/3 Dec 2026/IMG_9.jpg").readBytes())
        // a script outside the inbox: refused with the M244(3) sentence, nothing written
        val script = "echo hi".toByteArray()
        try {
            api.upload(app.ferry.core.itemOf(script, "run.bat").copy(dest = dest), app.ferry.core.BytesSource(script).open()) {}
            fail("run.bat outside the inbox must be refused")
        } catch (e: FerryException.ProgramRefused) {
            assertEquals("Ferry only puts programs and scripts into the Ferry inbox.", e.text)
        }
        assertFalse(File(tree, "Documents/3 Dec 2026/run.bat").exists())
        // a folder that is not there: bad_destination, never a redirect
        try {
            api.upload(app.ferry.core.itemOf(script, "a.txt").copy(dest = FsLoc("T", listOf("Gone"))), app.ferry.core.BytesSource(script).open()) {}
            fail("a missing folder must be refused")
        } catch (e: FerryException.BadDestination) {
            // expected
        }
        assertFalse(File(tree, "Gone").exists())
        // a bad folder name
        try {
            api.fsMkdir(FsLoc("T"), "a/b")
            fail("a name with a slash must be refused")
        } catch (e: FerryException.Http) {
            assertEquals(400, e.code)
        }
    }
}
