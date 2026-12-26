package app.ferry

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.ferry.cast.CastPhase
import app.ferry.core.HostPort
import app.ferry.core.model.CastRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.service.CastService
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.CastViewModel
import app.ferry.ui.phone.controller.ControllerViewModel
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.CastSinkImpl
import app.ferry.ui.tv.TvTextTargets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Ph18 (R1–R10, T8, M20, M21, PO7, PO13): the phone controller against the loopback TV receiver in this app (as
 * `CastLoopbackTest`). The idle TV opens Browse at once; "From PC" opens PC-B's `photo1.jpg` (`open`, not a cast);
 * the pad's centre / edge band / swipe send `ok` / `up` / `right`; TV Menu sends `menu`; with a cast video the slider
 * sends `seek_to`, volume +, and a TV text field (registered by the test: no TV screen in the loopback) gets the typed
 * text after the 300 ms debounce and `submit` on Done; a document from the Browse result handler (a FileProvider
 * `content://` URI, not MediaStore) is cast as `kind:document`; the receiver gone → "TV not found — is Ferry open on
 * the TV?" + Try again, back + `ON_RESUME` → connected again within 2 s. Every `ctl.tx` has its `ctl.ack`.
 * In the loopback, `key` and `open` are answered without touching the phone's own screens (B184).
 */
@RunWith(AndroidJUnit4::class)
class ControllerTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val tv get() = CastHelpers.tv
    private fun str(id: Int) = ctx.getString(id)

    private fun received(what: String, timeoutMs: Long = 8_000) =
        SendHelpers.waitUntil("TV received '$what'", timeoutMs) { CastSinkImpl.received.any { it == what || it.startsWith("$what ") } }

    private fun ctrlVm(sc: ActivityScenario<MainActivity>): ControllerViewModel {
        var vm: ControllerViewModel? = null
        sc.onActivity { vm = ViewModelProvider(it)[ControllerViewModel::class.java] }
        return checkNotNull(vm)
    }

    private fun castVm(sc: ActivityScenario<MainActivity>): CastViewModel {
        var vm: CastViewModel? = null
        sc.onActivity { vm = ViewModelProvider(it)[CastViewModel::class.java] }
        return checkNotNull(vm)
    }

    /** Ph23: the TV tab → the controller with the loopback TV answering. */
    private fun openController(sc: ActivityScenario<MainActivity>) {
        PhoneNav.waitSend(sc)
        PhoneNav.tapTab(sc, app.ferry.ui.nav.Tab.Tv)
        PhoneNav.waitScreen(sc, Screen.Controller)
        val vm = ctrlVm(sc)
        SendHelpers.waitUntil("controller connected", 15_000) { (vm.state.value?.api ?: 0) >= 2 } // Ph29a: the loopback TV says 3
    }

    /** Browse opens by itself on an idle TV (after the first fresh answer): wait for it, then close it with Back. */
    private fun closeBrowse(sc: ActivityScenario<MainActivity>) {
        SendHelpers.waitText(str(R.string.browse_from_phone), 15_000)
        SendHelpers.settle()
        d.pressBack()
        SendHelpers.waitUntil("Browse closed", 5_000) { !d.hasObject(By.text(str(R.string.browse_from_phone))) }
        PhoneNav.waitScreen(sc, Screen.Controller, "Back closes Browse first")
    }

    private fun prefs(pc: String = Probe.pc) {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(pc)
        AppGraph.prefs.lastTv = CastHelpers.loopback
        AppGraph.prefs.lastTvName = "Loopback TV"
    }

    /** Every command the phone sent has its acknowledgement in the event log (O3). */
    private fun assertAcked() {
        val lines = AppGraph.events.snapshot()
        val tx = lines.mapNotNull { Regex(""" ctl\.tx id=(\d+)""").find(it)?.groupValues?.get(1) }
        val ack = lines.mapNotNull { Regex(""" ctl\.ack id=(\d+)""").find(it)?.groupValues?.get(1) }.toSet()
        Probe.record("ctl_tx", tx.size)
        assertTrue("some commands sent", tx.isNotEmpty())
        SendHelpers.waitUntil("every ctl.tx acknowledged", 5_000) {
            val acks = AppGraph.events.snapshot().mapNotNull { Regex(""" ctl\.ack id=(\d+)""").find(it)?.groupValues?.get(1) }.toSet()
            tx.all { it in acks }
        }
        Probe.record("ctl_ack_seen", ack.size)
    }

    @Test
    fun browseFromPcAndPadKeys() {
        prefs(SendHelpers.pcB) // From PC lists PC-B's outbox (report.pdf, small.mp4, photo1.jpg)
        CastHelpers.launchLoopback().use { sc ->
            SendHelpers.waitConnected()
            openController(sc)
            // M21: the TV is idle → Browse is already open.
            SendHelpers.waitText(str(R.string.browse_from_phone))
            SendHelpers.settle()
            Shots.take("controller-idle-browse")
            SendHelpers.tap(str(R.string.browse_from_pc))
            SendHelpers.clickDesc("photo1.jpg")
            received("control open photos ×1 start=0")
            SendHelpers.waitUntil("open acknowledged", 5_000) { SendHelpers.logged("action=open") && SendHelpers.logged("result=applied") }

            // The pad: centre = OK, the edge band = that arrow (M25-C5), a swipe = an arrow by its larger axis.
            val pad = SendHelpers.findDesc(str(R.string.ctl_pad)).visibleBounds
            d.click(pad.centerX(), pad.centerY())
            received("control key ok")
            d.click(pad.centerX(), pad.top + 12)
            received("control key up")
            d.click(pad.left + 12, pad.centerY())
            received("control key left")
            d.swipe(pad.centerX() - pad.width() / 4, pad.centerY(), pad.centerX() + pad.width() / 4, pad.centerY(), 12)
            received("control key right")
            SendHelpers.tap(str(R.string.ctl_tv_menu))
            received("control key menu")
            // The phone's Back is never sent to the TV (M20).
            assertTrue(CastSinkImpl.received.none { it == "control key back" })
            assertAcked()
            Probe.record("controller_received", CastSinkImpl.received.toList())
        }
    }

    @Test
    fun videoSeekVolumeTextAndDocument() {
        prefs()
        CastHelpers.launchLoopback().use { sc ->
            openController(sc)
            closeBrowse(sc)
            CastHelpers.startCast(sc, CastRequest.VIDEO, listOf("CAST_60s.mp4"))
            SendHelpers.waitUntil("controller shows the video card", 15_000) { d.hasObject(By.desc(str(R.string.ctl_seek))) }
            SendHelpers.settle()
            Shots.take("controller-video-playing")

            // A tap at the middle of the seek bar: a 2.2 TV (api 3) gets `scrub` start/end (B16, Ph29b adapted;
            // 2.1: release → seek_to).
            val slider = SendHelpers.findDesc(str(R.string.ctl_seek)).visibleBounds
            d.click(slider.left + slider.width() / 2, slider.centerY())
            received("control scrub")
            SendHelpers.waitUntil("TV at ~30 s", 8_000) { tv.positionMs in 22_000..45_000 }

            // Volume (R5): with a video the Zoom | Volume control shows Fire TV volume (M230; Ph29b adapted: + sends
            // the absolute `volume {level}`, R21).
            if (AppGraph.casting.session.value?.tvV2?.volume?.let { it.max > 0 } == true) {
                SendHelpers.clickDesc(str(R.string.ctl_vol_up))
                received("control volume level")
            } else {
                Probe.record("controller_volume", "fixed volume on this emulator: row hidden (M13)")
            }

            // The TV's text field (R6): typed text arrives after the debounce; Done submits it.
            var value = "192.168.1."
            var submitted = false
            val field = TvTextTargets.Target("PC address", { value }, { value = it }, { submitted = true })
            TvTextTargets.addForTest(field)
            try {
                val edit = d.wait(Until.findObject(By.clazz("android.widget.EditText")), 15_000)
                checkNotNull(edit) { "no text field on the controller" }
                SendHelpers.settle()
                Shots.take("controller-text-field")
                edit.click() // focus: the Enter key goes to the focused field
                SendHelpers.settle()
                edit.text = "192.168.1.77"
                SendHelpers.waitUntil("text on the TV field", 5_000) { value == "192.168.1.77" }
                received("control text 192.168.1.77")
                d.pressEnter()
                SendHelpers.waitUntil("submit on Done", 5_000) { submitted }
            } finally {
                TvTextTargets.removeForTest(field)
            }

            // T8 / PO7 / E7: a document from Browse's result handler — a non-MediaStore content:// URI.
            sc.onActivity { CastService.stop(it) }
            SendHelpers.waitUntil("video cast over", 15_000) { AppGraph.casting.session.value?.phase == CastPhase.Ended }
            val pdf = File(ctx.filesDir, "logs/report.pdf").apply { parentFile!!.mkdirs() }
            PdfDocument().apply {
                val page = startPage(PdfDocument.PageInfo.Builder(300, 400, 1).create())
                page.canvas.drawText("Ferry test document", 20f, 40f, Paint().apply { textSize = 18f })
                finishPage(page)
                pdf.outputStream().use { writeTo(it) }
                close()
            }
            val uri = FileProvider.getUriForFile(ctx, "app.ferry.files", pdf)
            val cast = castVm(sc)
            sc.onActivity { cast.startDocument(it, uri) {} }
            SendHelpers.waitUntil("TV shows the document", 15_000) { CastSinkImpl.received.any { it == "cast document ×1" } }
            SendHelpers.waitUntil("document cast running", 15_000) { AppGraph.casting.session.value?.let { it.kind == CastRequest.DOCUMENT && it.phase == CastPhase.Playing } == true }
            sc.onActivity { CastService.stop(it) }
            assertAcked()
            Probe.record("controller_received", CastSinkImpl.received.toList())
        }
    }

    /** 2.3 Ph56 (D§8.5, 8.6, LR1): a book on the TV: its page and percent, Page buttons, Text size without Fit, Reading menu. */
    @Test
    fun bookOnTheTv() {
        prefs()
        CastHelpers.launchLoopback().use { sc ->
            openController(sc)
            closeBrowse(sc)
            val hub = app.ferry.ui.tv.TvStates.hub
            hub.publish("test-book", app.ferry.core.model.TvStateV2(
                screen = "doc", kind = CastRequest.DOCUMENT, title = "Pages", index = 2, count = 21,
                zoom = app.ferry.core.model.ZoomInfo(true, 1.2, 0.8, 2.0, "text"),
                page = app.ferry.core.model.PageInfo(5, 24), book = app.ferry.core.model.BookInfo("Pages", 34),
            ))
            try {
                SendHelpers.waitText("5 of 24 · 34 %")
                SendHelpers.waitText(ctx.getString(R.string.ctl_text_size_label, "120"))
                assertTrue("no Fit for text", !d.hasObject(By.text(str(R.string.ctl_zoom_fit))))
                SendHelpers.settle()
                Shots.take("controller-book")
                SendHelpers.clickDesc(str(R.string.ctl_page_next))
                received("control next")
                SendHelpers.clickDesc(str(R.string.ctl_page_prev))
                received("control prev")
                SendHelpers.tap(str(R.string.ctl_doc_menu))
                received("control key ok")
                SendHelpers.clickDesc(str(R.string.ctl_text_larger))
                received("control zoom level 1.4")
                // A PDF keeps Zoom and Fit.
                hub.publish("test-book", app.ferry.core.model.TvStateV2(
                    screen = "doc", kind = CastRequest.DOCUMENT, title = "Paper", index = 11, count = 80,
                    zoom = app.ferry.core.model.ZoomInfo(true, 1.0, 1.0, 4.0, "view"), page = app.ferry.core.model.PageInfo(12, 80),
                ))
                SendHelpers.waitText("12 of 80")
                assertTrue("Fit for a PDF", d.hasObject(By.text(str(R.string.ctl_zoom_fit))))
                SendHelpers.settle()
                Shots.take("controller-pdf")
            } finally {
                hub.clear("test-book")
            }
        }
    }

    @Test
    fun tvGoneThenBackOnResume() {
        prefs()
        CastHelpers.launchLoopback().use { sc ->
            openController(sc)
            closeBrowse(sc)
            val vm = ctrlVm(sc)
            CastReceiverHost.stopForTest()
            SendHelpers.waitUntil("receiver off", 10_000) { !CastReceiverHost.listening }
            SendHelpers.waitText(str(R.string.ctl_not_found), 30_000) // Ph23 (B19): only after 10 s unreachable
            assertTrue("Try again offered", d.hasObject(By.text(str(R.string.try_again))))
            SendHelpers.settle()
            Shots.take("controller-tv-not-found")
            CastReceiverHost.startForTest()
            SendHelpers.waitUntil("receiver on", 10_000) { CastReceiverHost.listening }
            sc.moveToState(Lifecycle.State.STARTED)
            val t0 = android.os.SystemClock.elapsedRealtime()
            sc.moveToState(Lifecycle.State.RESUMED)
            SendHelpers.waitUntil("reconnected", 5_000) { !vm.lost.value && vm.lastOkAt >= t0 }
            val ms = vm.lastOkAt - t0
            Probe.record("controller_reconnect_ms", ms)
            assertTrue("reconnected within 2 s of ON_RESUME: $ms ms", ms <= 2_000)
            SendHelpers.waitUntil("message gone", 5_000) { !d.hasObject(By.text(str(R.string.ctl_not_found))) }
        }
    }
}
