package app.ferry

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import app.ferry.core.model.ControlRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.CastViewModel
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import app.ferry.ui.phone.send.PreviewProbe
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.CastSinkImpl
import app.ferry.ui.tv.TvRemoteBridge
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph35 (X2, M236(b), design §4.1): the PC tab's "Play on TV" / "Show on TV" / "Slideshow on TV" against PC-F and the
 * loopback TV (debug CAST_RECEIVER): each button → the TV tab → the `open` the TV took (its list, start and PC
 * addresses). The preview (video, photo), the sheet (document, folder incl. one too long for the TV), picked files,
 * and no TV found: it waits, Cancel drops it, and a TV found meanwhile gets it. What the TV shows: `TvOpenFromPhoneTest`.
 */
@RunWith(AndroidJUnit4::class)
class PlayOnTvTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val t = FsLoc("T")
    private val y = FsLoc("T", listOf("Photos", "2024"))
    private fun str(id: Int, vararg a: Any) = ctx.getString(id, *a)

    private fun prefs(tv: HostPort?) {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))
        AppGraph.prefs.lastTv = tv
        AppGraph.prefs.lastTvName = if (tv == null) null else "Loopback TV"
        AppGraph.prefs.slideshowSeconds = 3
        TvRemoteBridge.lastOpen = null
    }

    private fun folder(sc: ActivityScenario<MainActivity>, loc: FsLoc) {
        PhoneNav.select(sc, Tab.Pc)
        PcProbe.loc = null
        sc.onActivity { it.nav!!.replaceAll(Screen.PcRoot) }
        SendHelpers.settle() // drawn: two folders at the same depth never follow each other in one frame in the app
        sc.onActivity { PcExplorer.openDeep(it.nav!!, loc) }
        SendHelpers.waitUntil("listing of $loc", 15_000) { PcProbe.loc == loc && PhoneNav.screen(sc) == Screen.PcFolder(loc) }
        SendHelpers.settle()
    }

    /** Taps [label]; the TV tab comes up and the TV takes one `open`, returned. */
    private fun toTv(sc: ActivityScenario<MainActivity>, label: String): ControlRequest {
        TvRemoteBridge.lastOpen = null
        SendHelpers.tapUntil(label, By.text(label), UiSelector().text(label)) { PhoneNav.tab(sc) == Tab.Tv }
        assertEquals(Screen.Controller, PhoneNav.screen(sc))
        SendHelpers.waitUntil("the TV took the open", 20_000) { TvRemoteBridge.lastOpen != null }
        SendHelpers.waitUntil("tv.open logged", 5_000) { SendHelpers.logged("tv.open from=pc") }
        val o = TvRemoteBridge.lastOpen!!
        Probe.record("tv_open", "${o.kind} ×${o.items!!.size} start=${o.start} interval=${o.intervalMs} ${o.items!![o.start!!].url}")
        // The address the TV got is the PC's file (as the TV would load it).
        Probe.http.newCall(Request.Builder().url(o.items!![o.start!!].url).build()).execute().use {
            assertEquals(200, it.code)
            assertEquals(o.items!![o.start!!].size, it.body!!.bytes().size.toLong())
        }
        return o
    }

    @Test
    fun everyWayFromThePcTab() {
        prefs(CastHelpers.loopback)
        CastHelpers.launchLoopback().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)

            // ---- A photo's preview: a slideshow of the folder's photos from it.
            folder(sc, y)
            SendHelpers.clickDesc("Beach 2.jpg")
            SendHelpers.waitUntil("preview open", 10_000) { PreviewProbe.open }
            SendHelpers.settle()
            Shots.take("pc-preview-tv")
            var o = toTv(sc, str(R.string.show_on_tv))
            assertEquals("photos", o.kind)
            assertEquals(List(5) { "Beach ${it + 1}.jpg" }, o.items!!.map { it.name })
            assertEquals(1, o.start)
            assertEquals(3_000L, o.intervalMs)
            assertTrue("dates for the TV's keys", o.items!!.all { (it.mtimeMs ?: 0) > 0 })
            assertFalse("Browse does not cover it", SendHelpers.hasFresh(By.text(str(R.string.browse_from_phone))))
            SendHelpers.settle()
            Shots.take("pc-tv-controller")

            // ---- A video's preview.
            folder(sc, t.child("Videos"))
            SendHelpers.clickDesc("clip.mp4")
            SendHelpers.waitUntil("preview open", 10_000) { PreviewProbe.open }
            o = toTv(sc, str(R.string.picker_play))
            assertEquals("video", o.kind)
            assertEquals(listOf("clip.mp4"), o.items!!.map { it.name })

            // ---- A document's sheet.
            folder(sc, t.child("Documents"))
            PhoneNav.openSheet("report.pdf") // 2.3 Ph57
            SendHelpers.settle()
            Shots.take("pc-sheet-tv")
            o = toTv(sc, str(R.string.show_on_tv))
            assertEquals("document", o.kind)
            assertEquals(listOf("report.pdf"), o.items!!.map { it.name })

            // ---- Two picked photos: only those.
            folder(sc, y)
            SendHelpers.longClickDesc("Beach 1.jpg")
            SendHelpers.waitUntil("selection", 10_000) { PcProbe.selected == setOf("Beach 1.jpg") }
            SendHelpers.clickDesc("Beach 4.jpg")
            SendHelpers.waitUntil("two picked", 10_000) { PcProbe.selected.size == 2 }
            SendHelpers.settle()
            Shots.take("pc-select-tv")
            o = toTv(sc, str(R.string.show_on_tv))
            assertEquals(listOf("Beach 1.jpg", "Beach 4.jpg"), o.items!!.map { it.name })
            // B7 (CO211): back on the PC tab the picks are still there; a new look at the PC (as after the lock screen) keeps them.
            PcProbe.selected = emptySet()
            PhoneNav.select(sc, Tab.Pc)
            SendHelpers.waitUntil("picks kept over the tab switch", 10_000) { PcProbe.selected == setOf("Beach 1.jpg", "Beach 4.jpg") }
            sc.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            sc.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            SendHelpers.waitConnected()
            SendHelpers.settle()
            assertEquals("picks kept over leaving Ferry", setOf("Beach 1.jpg", "Beach 4.jpg"), PcProbe.selected)

            // ---- A folder (long-press): no photos → says so; 600 photos → what fits, and the phone says there is more.
            folder(sc, t)
            longPress("Documents")
            SendHelpers.tap(str(R.string.slideshow_on_tv))
            SendHelpers.waitText(str(R.string.pc_no_photos), 10_000)
            d.pressBack()
            SendHelpers.waitUntil("sheet closed", 10_000) { PcProbe.sheetFor == null }
            folder(sc, t.child("Photos"))
            longPress("Holiday 600")
            SendHelpers.settle()
            Shots.take("pc-folder-sheet")
            o = toTv(sc, str(R.string.slideshow_on_tv))
            assertEquals("photos", o.kind)
            assertEquals("IMG_0001.jpg", o.items!![0].name)
            assertEquals(3_000L, o.intervalMs)
            assertTrue("cut: ${o.items!!.size}", o.items!!.size in 100..599)
            SendHelpers.waitText(str(R.string.tv_open_cut), 10_000)
            SendHelpers.settle()
            Shots.take("pc-tv-cut")
            assertEquals(5, CastSinkImpl.received.count { it.startsWith("control open") })
        }
    }

    /** Long-press on a folder row (a list) until its sheet is open. */
    private fun longPress(name: String) {
        repeat(3) {
            runCatching { SendHelpers.findText(name)!!.longClick() }
            if (runCatching { SendHelpers.waitUntil("sheet of $name", 4_000) { PcProbe.sheetFor == name } }.isSuccess) return
        }
        throw AssertionError("no sheet for $name")
    }

    /** Step 2 (B262): the Send tab's picks and preview → a cast from this phone; a mix of kinds is not offered. */
    @Test
    fun fromTheSendTab() {
        prefs(CastHelpers.loopback)
        for (n in listOf("CAST_1.jpg", "CAST_2.jpg")) CastHelpers.pick(n, false) // in MediaStore
        CastHelpers.pick("CAST_60s.mp4", true)
        val show = str(R.string.show_on_tv)
        val play = str(R.string.picker_play)
        CastHelpers.launchLoopback().use { sc ->
            PhoneNav.waitSend(sc)
            SendHelpers.pick("CAST_1.jpg")
            SendHelpers.pick("CAST_2.jpg")
            PhoneNav.waitSelection(sc, "CAST_1.jpg", "CAST_2.jpg")
            SendHelpers.settle()
            Shots.take("send-select-tv")
            SendHelpers.pick("CAST_60s.mp4") // a video too: neither button, but the reason
            SendHelpers.waitText(str(R.string.tv_pick_one_media), 10_000)
            assertFalse("no TV button for a mix", SendHelpers.hasFresh(By.text(show)) || SendHelpers.hasFresh(By.text(play)))
            SendHelpers.settle()
            Shots.take("send-select-tv-mixed")
            SendHelpers.pick("CAST_60s.mp4") // out again
            PhoneNav.waitSelection(sc, "CAST_1.jpg", "CAST_2.jpg")
            SendHelpers.tapUntil(show, By.text(show), UiSelector().text(show)) { PhoneNav.tab(sc) == Tab.Tv }
            SendHelpers.waitUntil("slideshow on the TV", 20_000) { CastHelpers.tv.let { it.kind == "photos" && it.count == 2 && it.playing } }
            assertEquals(Screen.Controller, PhoneNav.screen(sc))

            // The picks are still there (they can be sent too); cleared, the preview offers just its own item.
            PhoneNav.select(sc, Tab.Send)
            PhoneNav.waitSelection(sc, "CAST_1.jpg", "CAST_2.jpg")
            sc.onActivity { ViewModelProvider(it)["picker-Send", app.ferry.ui.phone.send.PickerViewModel::class.java].reset() }
            SendHelpers.waitUntil("nothing picked", 5_000) { PhoneNav.selection(sc).isEmpty() }
            SendHelpers.settle()
            SendHelpers.clickDesc("CAST_60s.mp4")
            SendHelpers.waitUntil("preview open", 10_000) { PreviewProbe.open }
            SendHelpers.settle()
            Shots.take("send-preview-tv")
            SendHelpers.tapUntil(play, By.text(play), UiSelector().text(play)) { PhoneNav.tab(sc) == Tab.Tv }
            SendHelpers.waitUntil("video on the TV", 20_000) { CastHelpers.tv.let { it.kind == "video" && it.playing && it.title == "CAST_60s.mp4" } }
            sc.onActivity { app.ferry.service.CastService.stop(it) }
            SendHelpers.waitUntil("cast over", 15_000) { AppGraph.casting.session.value?.phase == app.ferry.cast.CastPhase.Ended }
        }
    }

    @Test
    fun noTvYetWaitsAndCancelDropsIt() {
        prefs(null)
        CastHelpers.launchLoopback().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            var vm: CastViewModel? = null
            sc.onActivity { vm = ViewModelProvider(it)[CastViewModel::class.java] }
            val show = str(R.string.show_on_tv)

            fun choose() {
                folder(sc, t.child("Documents"))
                PhoneNav.openSheet("report.pdf")
                SendHelpers.tapUntil(show, By.text(show), UiSelector().text(show)) { PhoneNav.tab(sc) == Tab.Tv }
                SendHelpers.waitText(str(R.string.tv_open_waiting, "report.pdf"), 10_000)
            }

            // The loopback TV answers this phone's broadcast too (run 51162549751), so it is off until the last part.
            CastReceiverHost.stopForTest()
            SendHelpers.waitUntil("receiver off", 10_000) { !CastReceiverHost.listening }

            // No TV answers: it waits and says so; Cancel drops it.
            choose()
            assertTrue("still looking: not called missing yet (B405)", vm!!.finding.value)
            SendHelpers.waitText(str(R.string.ctl_not_found), 30_000)
            SendHelpers.settle()
            Shots.take("pc-tv-waiting")
            val cancel = str(R.string.cancel)
            SendHelpers.tapUntil("Cancel", By.text(cancel), UiSelector().text(cancel)) { vm!!.pending.value == null }
            assertTrue(SendHelpers.logged("tv.open from=pc result=cancelled"))

            // Leaving the TV tab drops it too: nothing starts later by itself.
            choose()
            PhoneNav.select(sc, Tab.Send)
            SendHelpers.waitUntil("dropped on leaving", 5_000) { vm!!.pending.value == null }

            // Chosen again, then the TV is found (its address typed): it opens there.
            choose()
            assertEquals(null, TvRemoteBridge.lastOpen)
            CastReceiverHost.startForTest()
            SendHelpers.waitUntil("receiver on", 10_000) { CastReceiverHost.listening }
            sc.onActivity { vm!!.tryAddress("127.0.0.1") }
            SendHelpers.waitUntil("the TV took the open", 20_000) { TvRemoteBridge.lastOpen?.items?.firstOrNull()?.name == "report.pdf" }
            SendHelpers.waitUntil("nothing waits any more", 5_000) { vm!!.pending.value == null }
        }
    }

    /** B7 (CO201): an album of 600 photos cast from this phone: the TV takes the first part, and the phone says so. */
    @Test
    fun aBigAlbumFromThePhoneIsNotRefused() {
        prefs(CastHelpers.loopback)
        val one = app.ferry.media.CastFiles.build(ctx.contentResolver, listOf(CastHelpers.pick("CAST_1.jpg", false))).single()
        val files = List(600) { app.ferry.core.cast.CastFile("Holiday photo %04d.jpg".format(it), "image/jpeg", one.source) }
        CastHelpers.launchLoopback().use { sc ->
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Tv)
            sc.onActivity {
                val id = AppGraph.casting.handOver(app.ferry.cast.CastPlan(CastHelpers.loopback, "Loopback TV", "photos", files, 5_000))
                app.ferry.service.CastService.start(it, id)
            }
            SendHelpers.waitUntil("slideshow on the TV", 20_000) { CastHelpers.tv.let { it.kind == "photos" && it.playing } }
            val s = AppGraph.casting.session.value!!
            Probe.record("cast_cut", "count=${s.count} tv=${CastHelpers.tv.count}")
            assertTrue("cut: ${s.count}", s.cut && s.count in 100..599)
            assertEquals(s.count, CastHelpers.tv.count)
            SendHelpers.waitText(str(R.string.tv_open_cut), 10_000)
            SendHelpers.settle()
            Shots.take("cast-cut")
            sc.onActivity { app.ferry.service.CastService.stop(it) }
            SendHelpers.waitUntil("cast over", 15_000) { AppGraph.casting.session.value?.phase == app.ferry.cast.CastPhase.Ended }
        }
    }

    /** B688: Browse opens by itself for an idle TV; when a cast starts right after, it goes and the controller is seen. */
    @Test
    fun browseThatOpenedByItselfGoesWhenACastStarts() {
        prefs(CastHelpers.loopback)
        val one = app.ferry.media.CastFiles.build(ctx.contentResolver, listOf(CastHelpers.pick("CAST_1.jpg", false)))
        CastHelpers.launchLoopback().use { sc ->
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Tv)
            SendHelpers.waitText(str(R.string.browse_from_phone), 20_000)
            sc.onActivity {
                val id = AppGraph.casting.handOver(app.ferry.cast.CastPlan(CastHelpers.loopback, "Loopback TV", "photos", one, 5_000))
                app.ferry.service.CastService.start(it, id)
            }
            SendHelpers.waitUntil("slideshow on the TV", 20_000) { CastHelpers.tv.let { it.kind == "photos" && it.playing } }
            SendHelpers.waitUntil("Browse is gone", 10_000) {
                !SendHelpers.hasFresh(androidx.test.uiautomator.By.textContains(str(R.string.browse_from_phone)))
            }
            sc.onActivity { app.ferry.service.CastService.stop(it) }
            SendHelpers.waitUntil("cast over", 15_000) { AppGraph.casting.session.value?.phase == app.ferry.cast.CastPhase.Ended }
        }
    }
}
