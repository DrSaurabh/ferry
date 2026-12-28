package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.core.cast.ReceivedFiles
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.service.TvStandbyService
import app.ferry.share.TvShare
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvName
import app.ferry.ui.tv.TvReceived
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.random.Random

/**
 * 2.3 Ph53 (rule 0; design §4.1): the TV receives and shows what was copied to it, over its real server: identical, with its date,
 * nothing replaced, mixed or half; only the copied files are seen; also in standby. A program or a foreign APK stays a file.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class TvShareTest {
    private val dir get() = ReceivedFiles.dir(Probe.context.filesDir)
    private val old = 1_551_789_296_000L // the date ShareClient sends

    @Before fun ready() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        dir.deleteRecursively()
        TvHelpers.leaveTouchMode()
    }

    @After fun tidy() {
        dir.deleteRecursively()
        TvName.shown.value = TvName.Shown.No
    }

    private fun names() = dir.list().orEmpty().sorted()
    /** Name, size, date and content of every file (rule 0, clause 11). */
    private fun state() = dir.listFiles().orEmpty().sortedBy { it.name }.map { listOf(it.name, it.length(), it.lastModified(), Probe.sha256(it.readBytes())) }
    private fun send(name: String, b: ByteArray, batch: String = "aa;1;1") = ShareClient.send(name, b, batch)

    private fun open(block: (TvHelpers) -> Unit) = LaunchHelpers.launch().use { sc ->
        SendHelpers.waitConnected()
        SendHelpers.waitUntil("the TV answers", 15_000) { CastReceiverHost.listening }
        block(TvHelpers(sc))
    }

    @Test fun a_receivesAndShowsOnlyWhatWasCopied() = open { t ->
        val info = ShareClient.get("info").body
        assertTrue(info, info.contains("\"device_type\":\"tv\"") && info.contains(AppGraph.prefs.deviceId) && info.contains("\"upload\""))
        val photo = Probe.http.newCall(okhttp3.Request.Builder().url(outbox("photo1.jpg")).build()).execute().use { it.body!!.bytes() }
        val a = send("holiday.jpg", photo)
        assertEquals(a.toString(), 200, a.code)
        assertTrue(a.body, a.body.contains("\"date_kept\":true"))
        assertEquals("identical", Probe.sha256(photo), Probe.sha256(File(dir, "holiday.jpg").readBytes()))
        assertEquals("its date", old / 1000, File(dir, "holiday.jpg").lastModified() / 1000)
        SendHelpers.waitText(Probe.context.getString(R.string.tv_arrived, "Mia's phone", "holiday.jpg"), 4_000)
        Shots.take("tv-arrived-bar")
        // the same once more, then another one of that name
        assertTrue(send("holiday.jpg", photo).body.contains("skipped"))
        val other = Random(2).nextBytes(20_000)
        assertTrue(send("holiday.jpg", other).body.contains("holiday (1).jpg"))
        assertEquals(listOf("holiday (1).jpg", "holiday.jpg"), names())
        val before = state()
        // what others see: these two and nothing else of the TV
        val l = ShareClient.get("fs/list?root=received").body
        assertTrue(l, l.contains("\"total\":2") && l.contains("$old"))
        assertTrue(ShareClient.get("fs/roots").body.let { it.contains("received") && !it.contains("photos") && !it.contains("downloads") })
        assertEquals(200, ShareClient.get("fs/thumb?root=received&p=holiday.jpg").code)
        for (bad in listOf("fs/file?root=received&p=..&p=shared_prefs", "fs/file?root=received&p=.hidden", "fs/file?root=photos&p=all", "fs/list?root=received&p=x")) assertTrue(bad, ShareClient.get(bad).code in 400..404)
        assertEquals("looking changes nothing", before, state())
        SendHelpers.waitUntil("the row is there", 10_000) { TvReceived.entries(Probe.context).size == 2 }
        assertEquals("the last one that came is first, whatever its date", "holiday (1).jpg", TvReceived.entries(Probe.context).first().file.name)
    }

    private fun outbox(name: String): String {
        val l = Probe.get("/api/v1/outbox")
        val url = Regex("\\{[^{}]*\"name\": *\"${Regex.escape(name)}\"[^{}]*\\}").find(l)!!.value.let { Regex("\"url\": *\"([^\"]+)\"").find(it)!!.groupValues[1] }
        return "http://${Probe.pc}$url"
    }

    @Test fun b_twentyAtOnceACutOneAndADamagedOne() = open {
        val bodies = (1..20).map { Random(it).nextBytes(60_000 + it) }
        val codes = Collections.synchronizedList(mutableListOf<Int>())
        val go = CountDownLatch(1)
        val threads = bodies.indices.map { i ->
            Thread {
                go.await()
                while (true) { // two at a time per device: 503 busy = the same again a little later, as every sender does
                    val a = send("b.txt", bodies[i], "bb;${i + 1};20")
                    if (a.code == 503) { Thread.sleep(200); continue }
                    codes += a.code
                    break
                }
            }.apply { start() }
        }
        go.countDown()
        threads.forEach { it.join() }
        assertEquals(List(20) { 200 }, codes.toList())
        assertEquals(20, names().size)
        assertEquals("each content once", bodies.map { Probe.sha256(it) }.toSet(), dir.listFiles()!!.map { Probe.sha256(it.readBytes()) }.toSet())
        val b = Random(99).nextBytes(100_000)
        val head = "POST /api/v1/upload?name=%s&size=${b.size} HTTP/1.1\r\nHost: 127.0.0.1:8766\r\nX-Ferry-Sha256: trailer\r\nContent-Length: ${b.size + 64}\r\n\r\n"
        assertEquals("damaged", 422, ServerSafetyHelpers.raw("127.0.0.1", 8766, head.format("damaged.jpg"), b + Probe.sha256(b + 1.toByte()).toByteArray()).code)
        java.net.Socket("127.0.0.1", 8766).use { it.getOutputStream().apply { write(head.format("cut.jpg").toByteArray()); write(b, 0, 50_000); flush() } }
        SendHelpers.waitUntil("nothing half is left", 15_000) { names().size == 20 && names().none { it.contains("cut") || it.endsWith(".part") } }
        val big = ServerSafetyHelpers.raw("127.0.0.1", 8766, "POST /api/v1/upload?name=big.mkv&size=${ReceivedFiles.MAX_BYTES + 1} HTTP/1.1\r\nHost: 127.0.0.1:8766\r\nX-Ferry-Sha256: trailer\r\nContent-Length: ${ReceivedFiles.MAX_BYTES + 65}\r\n\r\n")
        assertEquals("above 2 GB", 413, big.code)
        assertEquals(20, names().size)
    }

    /** Clause 9: an EXE and an APK that isn't Ferry are files in the row; OK installs and runs nothing. */
    @Test fun c_programsStayFiles() = open { t ->
        assertEquals(200, send("setup.exe", Random(3).nextBytes(5_000)).code)
        assertEquals(200, send("game.apk", Random(4).nextBytes(5_000)).code)
        assertEquals("nothing opens by itself", Screen.TvHome, t.screen())
        for ((name, line) in listOf("setup.exe" to "kind=received_other shown=message", "game.apk" to "kind=received_apk shown=not_ferry")) {
            focus(t, name)
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil(name, 10_000) { SendHelpers.logged("card.ok $line") }
            assertEquals(Screen.TvHome, t.screen())
        }
        assertEquals(listOf("game.apk", "setup.exe"), names())
    }

    /** The row From other devices, the card [title]. */
    private fun focus(t: TvHelpers, title: String) {
        t.downToRow("phones")
        repeat(12) {
            if (t.title == title) return
            val i = t.current!!.index
            val right = TvReceived.entries(Probe.context).indexOfFirst { it.file.name == title } > i
            t.press(if (right) "right" else "left") { it != null && it.index != i }
        }
        check(t.title == title) { t.describe() }
    }

    /** OK opens the TV's own copy: photo, video, text, PDF, book. */
    @Test fun d_okOpensFiveKinds() = open { t ->
        fun get(name: String) = Probe.http.newCall(okhttp3.Request.Builder().url(outbox(name)).build()).execute().use { it.body!!.bytes() }
        send("one.jpg", get("photo1.jpg"), "dd;1;5")
        send("film.mp4", get("small.mp4"), "dd;2;5")
        send("words.txt", "Text for the TV\n".repeat(50).toByteArray(), "dd;3;5")
        send("book.epub", EpubFixtures.readingBook(), "dd;4;5")
        send("paper.pdf", pdf(), "dd;5;5")
        SendHelpers.settle()
        Thread.sleep(6_000) // the bar has gone, the pictures are there
        for ((name, want) in listOf<Pair<String, (Screen?) -> Boolean>>(
            "one.jpg" to { it is Screen.TvViewer }, "film.mp4" to { it is Screen.TvPlayer }, "words.txt" to { it is Screen.TvDoc && it.kind == Screen.TvDoc.TEXT },
            "book.epub" to { it is Screen.TvBook }, "paper.pdf" to { it is Screen.TvDoc && it.kind == Screen.TvDoc.PDF })) {
            focus(t, name)
            if (name == "one.jpg") Shots.take("tv-from-other-devices")
            t.ok("$name opens") { want(it) }
            if (name == "film.mp4") SendHelpers.waitUntil("the video plays from the TV's own copy", 20_000) { SendHelpers.logged("play event=first_frame") }
            SendHelpers.settle()
            Shots.take("tv-received-" + name.substringAfterLast('.'))
            t.pop()
            SendHelpers.waitUntil("home again", 10_000) { t.screen() is Screen.TvHome }
            Thread.sleep(1_500) // Home puts its focus back first; a key before that would be lost
            t.waitFocus("the card has the focus again") { t.title == name }
        }
    }

    private fun pdf(): ByteArray {
        val d = android.graphics.pdf.PdfDocument()
        val p = d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 400, 1).create())
        p.canvas.drawText("A page", 50f, 100f, android.graphics.Paint().apply { textSize = 30f })
        d.finishPage(p)
        return java.io.ByteArrayOutputStream().also { d.writeTo(it); d.close() }.toByteArray()
    }

    /** B2: the TV's name counts at once, for the TV and for others. */
    @Test fun e_theTvsName() = open { t ->
        // the API 25 image is a small phone held upright: seven lines of buttons don't fit there, and no TV looks like that
        if (Probe.context.resources.displayMetrics.let { it.widthPixels < it.heightPixels }) return@open Probe.record("tv_name", "not on an upright screen")
        val before = AppGraph.deviceName
        t.waitFocus("a card focused", 20_000) { t.current != null }
        fun menu() {
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            repeat(3) { i ->
                t.key(KeyEvent.KEYCODE_DPAD_DOWN)
                SendHelpers.waitUntil("row ${i + 1}", 3_000) { TvMenu.selected.value == i + 1 }
            }
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("the names", 5_000) { TvName.shown.value == TvName.Shown.Names && app.ferry.ui.overlay.OverlayHost.focusedButton == "tv_name.type" }
            SendHelpers.settle()
        }
        menu()
        Shots.take("tv-name")
        t.key(KeyEvent.KEYCODE_DPAD_UP) // the names are above: Kitchen TV
        SendHelpers.settle()
        t.key(KeyEvent.KEYCODE_DPAD_CENTER)
        SendHelpers.waitUntil("a name is picked", 5_000) { TvName.shown.value == TvName.Shown.No }
        val names = TvName.OFFERED.map { Probe.context.getString(it) }
        assertTrue(AppGraph.deviceName, AppGraph.deviceName in names)
        assertTrue(ShareClient.get("info").body.contains(AppGraph.deviceName.substringBefore('\'')))
        SendHelpers.waitText(AppGraph.deviceName)
        menu()
        t.key(KeyEvent.KEYCODE_DPAD_CENTER)
        SendHelpers.waitUntil("typing", 5_000) { TvName.shown.value == TvName.Shown.Typing && app.ferry.ui.tv.TvTextTargets.current() != null }
        SendHelpers.settle()
        Shots.take("tv-name-type")
        app.ferry.ui.tv.TvTextTargets.apply("  Grandma's   TV ", submit = true) // as the phone's controller does
        SendHelpers.waitUntil("saved", 5_000) { AppGraph.deviceName == "Grandma's TV" }
        t.main { TvName.set(null) }
        assertEquals("the default again", before, AppGraph.deviceName)
        SendHelpers.waitUntil("no overlay", 5_000) { TvName.shown.value == TvName.Shown.No }
    }

    /** In standby (a real TV only) it still takes files, and shows nothing. */
    @Test fun z_standbyReceives() {
        open { t -> t.waitFocus("a card focused", 20_000) { t.current != null } }
        if (!TvStandbyService.running) return Probe.record("tv_share_standby", "no standby on this image")
        SendHelpers.waitUntil("not in front", 10_000) { !CastReceiverHost.inFront }
        val b = Random(7).nextBytes(50_000)
        assertEquals(200, send("standby.jpg", b).code)
        assertArrayEquals(b, File(dir, "standby.jpg").readBytes())
        assertTrue(TvShare.arrived.value.let { it == null || it.name != "standby.jpg" })
        assertFalse(CastReceiverHost.inFront)
        Probe.record("tv_share_standby", "received")
    }
}
