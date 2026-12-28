package app.ferry

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.media.DownloadSinks.Place
import app.ferry.core.HostPort
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.child
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.pc.LookViewModel
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import app.ferry.ui.phone.send.PreviewProbe
import app.ferry.ui.reader.phone.PhoneReaderProbe
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * 2.3 Ph57 (D3, H245, design §9): a tap on a file of another device shows it. It is copied into Ferry's cache and compared with
 * the device's checksum first (PC-I2 answers two wrong ones: nothing is shown or kept), nothing appears in Downloads, the
 * copies are offered under "Continue reading" and open without the device; what Ferry can't show gets the sheet.
 */
@RunWith(AndroidJUnit4::class)
class PhonePreviewTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val docs = FsLoc("T", listOf("Documents"))
    private val dir = docs.child("Reader")

    @Before fun fresh() = AppGraph.docs.clear()
    @After fun tidy() { AppGraph.debugPeers = emptyList() }

    private fun start(pc: String, loc: FsLoc, test: (ActivityScenario<MainActivity>) -> Unit) {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(pc)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { PcExplorer.openDeep(it.nav!!, loc) }
            SendHelpers.waitUntil("$loc listed", 20_000) { PcProbe.loc == loc && PhoneNav.screen(sc) == Screen.PcFolder(loc) }
            test(sc)
        }
    }

    private fun tapFile(name: String) = SendHelpers.tapUntil(name, By.text(name), UiSelector().text(name)) { PhoneReaderProbe.name == name }

    private fun shown(what: String) = SendHelpers.waitUntil("$what is shown", 60_000) {
        check(PhoneReaderProbe.message == null) { "message " + ctx.getString(PhoneReaderProbe.message!!) }
        PhoneReaderProbe.ready
    }

    private fun closed() = SendHelpers.waitUntil("reader closed", 10_000) { PhoneReaderProbe.name == null }

    @Test fun aTapShowsTheFile() = start(Probe.arg("pcF", "10.0.2.2:18771"), docs) { sc ->
        PublicFolders.list(Place.Downloads).forEach { it.delete() }
        val before = PublicFolders.list(Place.Downloads).map { it.name }
        val pc = (AppGraph.connection.state.value as ConnectionState.Connected)

        tapFile("notes.txt")
        shown("the text")
        val kept = AppGraph.docs.list().single()
        val want = Probe.http.newCall(Request.Builder().url(pc.api.absoluteUrl(pc.api.fsFileUrl(docs.child("notes.txt")))).build()).execute().use { it.body!!.bytes() }
        assertArrayEquals("the copy is the PC's file", want, AppGraph.docs.file(kept).readBytes())
        assertEquals("kept under its checksum", Probe.sha256(want), kept.key)
        d.pressBack()
        closed()
        assertEquals("back in the folder", Screen.PcFolder(docs), PhoneNav.screen(sc))

        // ---- ⋮ has the sheet, also for a file that a tap shows; a file nobody can show gets it from the tap
        PhoneNav.openSheet("report.pdf")
        assertFalse(SendHelpers.hasFresh(By.textContains(ctx.getString(R.string.preview_unknown))))
        d.pressBack()
        SendHelpers.waitUntil("sheet closed", 10_000) { PcProbe.sheetFor == null }
        tapFile("report.pdf")
        shown("the PDF")
        assertEquals(ctx.getString(R.string.reader_page, 1, 40), PhoneReaderProbe.place)
        SendHelpers.settle()
        Shots.take("reader-pdf")
        assertEquals("nothing appears in Downloads", before, PublicFolders.list(Place.Downloads).map { it.name })
        d.pressBack()
        closed()

        sc.onActivity { it.nav!!.push(Screen.PcFolder(dir)) }
        SendHelpers.waitUntil("Reader listed", 15_000) { PcProbe.loc == dir }
        SendHelpers.tapUntil("Letter.docx", By.text("Letter.docx"), UiSelector().text("Letter.docx")) { PcProbe.sheetFor == "Letter.docx" }
        SendHelpers.waitText(ctx.getString(R.string.preview_unknown))
        SendHelpers.settle()
        Shots.take("sheet-unknown")
        d.pressBack()
        SendHelpers.waitUntil("sheet closed", 10_000) { PcProbe.sheetFor == null }

        // ---- a damaged file says so
        tapFile("Damaged.pdf")
        SendHelpers.waitUntil("says so", 30_000) { PhoneReaderProbe.message == R.string.doc_broken }
        SendHelpers.waitText(ctx.getString(R.string.doc_broken))
        assertTrue(SendHelpers.logged("preview event=failed kind=pdf reason=cant_show"))
        SendHelpers.settle()
        Shots.take("reader-damaged")
        val back = ctx.getString(R.string.back)
        SendHelpers.tapUntil("the reader's ←", By.desc(back), UiSelector().description(back)) { PhoneReaderProbe.name == null }

        // ---- Continue reading: newest first, without the damaged one; opens without the device
        sc.onActivity { while (it.nav!!.pop()) Unit }
        PhoneNav.waitScreen(sc, Screen.PcRoot)
        SendHelpers.waitText(ctx.getString(R.string.continue_reading))
        assertEquals(listOf("report.pdf", "notes.txt"), AppGraph.docs.list().map { it.name })
        SendHelpers.settle()
        Shots.take("continue-reading")
        SendHelpers.tapUntil("report.pdf", By.text("report.pdf"), UiSelector().text("report.pdf")) { PhoneReaderProbe.name == "report.pdf" }
        shown("the PDF again")
        d.pressBack()
        closed()
        assertEquals("report.pdf", AppGraph.docs.list().first().name)
        val away = AppGraph.docs.list().first().copy(device = DeviceKey("abcdefabcdefabcd", "Mia's PC"))
        sc.onActivity { it.nav!!.push(Screen.Reader(away)) }
        shown("the PDF of a PC that isn't there")
        d.pressBack()
        closed()
    }

    @Test fun aWrongChecksumTwiceShowsNothing() {
        val pc = Probe.arg("pcI2", "10.0.2.2:18773")
        val name = "flip-reader-" + System.currentTimeMillis() + ".txt"
        val body = "Ferry Ph57: two wrong hashes, nothing shown\n".repeat(200).toByteArray()
        val up = Request.Builder().url("http://$pc/api/v1/upload?name=$name&size=${body.size}&mtime=1700000000000")
            .post(okhttp3.RequestBody.create(null, body)).build()
        Probe.http.newCall(up).execute().use { check(it.code == 200) { "upload → ${it.code}" } }
        start(pc, FsLoc("inbox")) {
            tapFile(name)
            SendHelpers.waitUntil("refused", 60_000) { PhoneReaderProbe.message == R.string.doc_not_intact }
            SendHelpers.waitText(ctx.getString(R.string.doc_not_intact))
            assertEquals("nothing kept", emptyList<String>(), AppGraph.docs.dir.list().orEmpty().filter { it != "list.json" })
            assertTrue(SendHelpers.logged("preview event=failed kind=text reason=hash"))
            assertEquals("fetched twice", 2, AppGraph.ringLog.snapshot().count { it.contains(" verify dir=down result=mismatch size=${body.size}") })
            SendHelpers.settle()
            Shots.take("reader-not-intact")
            // ---- the PC answers right from now on
            val again = ctx.getString(R.string.try_again)
            SendHelpers.tapUntil(again, By.text(again), UiSelector().text(again)) { PhoneReaderProbe.message == null }
            shown("the text")
            d.pressBack()
            closed()
        }
    }

    /** Back while the other phone still counts its checksum: nothing is kept, the folder is there. */
    @Test fun backCancels() {
        val peer = HostPort.parse(Probe.arg("peerP", "10.0.2.2:18775"))!!
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            AppGraph.debugPeers = listOf(peer)
            PhoneNav.select(sc, Tab.Pc)
            var look: LookViewModel? = null
            sc.onActivity { look = androidx.lifecycle.ViewModelProvider(it)[LookViewModel::class.java] }
            val key = DeviceKey(Probe.arg("peerId", ""), "Test phone")
            sc.onActivity { look!!.choose(Device(key, Device.PHONE, peer.host, peer.port, "2.3.0", listOf("fs"))) }
            SendHelpers.waitUntil("the phone is there", 30_000) { look!!.other.value?.api != null }
            val down = FsLoc("downloads")
            sc.onActivity { it.nav!!.push(Screen.PcFolder(down, key)) }
            SendHelpers.waitUntil("its Downloads", 20_000) { PcProbe.loc == down }
            val e = PcProbe.listing!!.entries.first { it.name.endsWith(".txt") || it.name.endsWith(".pdf") }
            tapFile(e.name)
            SendHelpers.waitText(ctx.getString(R.string.doc_checking, e.name), 7_000)
            Shots.take("reader-checking")
            d.pressBack()
            closed()
            SendHelpers.waitUntil("nothing is kept", 10_000) { AppGraph.docs.dir.list().orEmpty().isEmpty() }
            assertEquals(Screen.PcFolder(down, key), PhoneNav.screen(sc))
        }
    }

    /** B577 for the folders of other devices: near its end a grid slid back when the preview hid the bottom bar, and stayed there. */
    @Test fun aFolderKeepsItsPlace() = start(Probe.arg("pcF", "10.0.2.2:18771"), FsLoc("T", listOf("Photos", "Holiday 600"))) { sc ->
        fun seen(): List<String> {
            SendHelpers.settle()
            SendHelpers.clearNodeCache()
            return d.findObjects(By.desc(Pattern.compile("IMG_\\d+\\.jpg"))).mapNotNull { runCatching { it.contentDescription }.getOrNull() }.sorted()
        }
        val more = ctx.getString(R.string.pc_show_more)
        for (i in 1..160) { // by hand: the first thing that scrolls here is the row with the path
            d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 4, 4)
            if (i % 4 == 0 && SendHelpers.hasFresh(By.text(more))) break
        }
        SendHelpers.waitText(more)
        val before = seen()
        assertTrue("near the end: $before", "IMG_0500.jpg" in before)
        SendHelpers.clickDesc(before[before.size / 2])
        SendHelpers.waitUntil("preview", 10_000) { PreviewProbe.open }
        SendHelpers.settle()
        d.pressBack()
        SendHelpers.waitUntil("preview closed", 10_000) { !PreviewProbe.open }
        val after = seen()
        Probe.record("folder_place", "$before → $after")
        assertEquals("the same photos are on screen", before, after)
        assertEquals(Tab.Pc, PhoneNav.tab(sc))
    }
}
