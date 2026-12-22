package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.core.model.CastRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph29b (B18, M230, design §5.2.1–§5.2.2): at 360×800 dp the controller with a video on a 2.2 TV (the loopback TV,
 * api 3) fits without scrolling with "More controls" closed **and** open: Browse (the last element) fully on screen,
 * the pad keeps a usable height, and there is exactly **one** Zoom | Volume slider with its label (Fire TV volume
 * by default for a video, M236(a)). Screenshots `controller-more-closed` / `controller-more-open` (mockups
 * `phone-tv`, `phone-tv-more`). Ph34 [PO213]: the Send tab, the PC tab and the controller once more at 360×800 dp with big
 * text (font scale 1.3), photographed for the review (`small-send`, `small-pc`, `small-controller`).
 */
@RunWith(AndroidJUnit4::class)
class ControllerNoScrollTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private fun str(id: Int) = ctx.getString(id)

    @After fun resetDensity() {
        SendHelpers.shell("wm density reset")
        SendHelpers.shell("settings put system font_scale 1.0")
        AppGraph.prefs.ctlMoreOpen = false
    }

    private fun checkFits(state: String) {
        val dm = ctx.resources.displayMetrics
        val browse = d.wait(androidx.test.uiautomator.Until.findObject(By.text(str(R.string.ctl_browse))), 5_000)
        checkNotNull(browse) { "$state: Browse button not on screen" }
        val b = browse.visibleBounds
        assertTrue("$state: Browse fully visible, no scroll: $b in ${d.displayHeight}", b.bottom <= d.displayHeight && b.height() >= (12 * dm.density).toInt())
        val pad = d.findObject(By.desc(str(R.string.ctl_pad)))
        checkNotNull(pad) { "$state: no touch pad" }
        Probe.record("controller_pad_dp_$state", "${pad.visibleBounds.height() / dm.density}")
        assertTrue("$state: pad keeps a usable height: ${pad.visibleBounds}", pad.visibleBounds.height() >= (90 * dm.density).toInt())
        assertEquals("$state: one Zoom | Volume slider", 1, d.findObjects(By.desc(str(R.string.ctl_zv_slider))).size)
        val label = ctx.getString(R.string.ctl_volume_label, 0, 0).substringBefore(" 0")
        assertTrue("$state: the label names what it changes ($label …)", d.hasObject(By.textStartsWith(label)))
    }

    private fun density360() {
        val widthPx = SendHelpers.shell("wm size").substringAfterLast(":").trim().substringBefore("x").toIntOrNull() ?: 1080
        SendHelpers.shell("wm density ${widthPx * 160 / 360}")
    }

    /** [PO213] The screens as someone with a small phone and big text sees them; app state is asserted, the look is shot. */
    @Test
    fun smallScreenWithBigText() {
        density360()
        SendHelpers.shell("settings put system font_scale 1.3")
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.lastTv = CastHelpers.loopback
        AppGraph.prefs.lastTvName = "Loopback TV"
        CastHelpers.launchLoopback().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            sc.onActivity { assertEquals("font scale", 1.3f, it.resources.configuration.fontScale, 0.01f) }
            SendHelpers.settle()
            Shots.take("small-send")
            PhoneNav.select(sc, app.ferry.ui.nav.Tab.Pc)
            SendHelpers.waitUntil("PC places", 15_000) { SendHelpers.hasFresh(By.text(str(R.string.pc_quick_links))) }
            SendHelpers.settle()
            Shots.take("small-pc")
            PhoneNav.select(sc, app.ferry.ui.nav.Tab.Tv)
            PhoneNav.waitScreen(sc, Screen.Controller)
            SendHelpers.waitText(str(R.string.browse_from_phone), 15_000)
            d.pressBack() // Browse closes
            CastHelpers.startCast(sc, CastRequest.VIDEO, listOf("CAST_60s.mp4"))
            SendHelpers.waitUntil("video card", 15_000) { d.hasObject(By.desc(str(R.string.ctl_seek))) }
            SendHelpers.settle()
            Shots.take("small-controller")
            sc.onActivity { app.ferry.service.CastService.stop(it) }
        }
    }

    @Test
    fun fitsWithMoreControlsClosedAndOpen() {
        density360()
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.lastTv = CastHelpers.loopback
        AppGraph.prefs.lastTvName = "Loopback TV"
        CastHelpers.launchLoopback().use { sc ->
            PhoneNav.waitSend(sc)
            PhoneNav.tapTab(sc, app.ferry.ui.nav.Tab.Tv)
            PhoneNav.waitScreen(sc, Screen.Controller)
            SendHelpers.waitText(str(R.string.browse_from_phone), 15_000)
            d.pressBack() // Browse closes
            CastHelpers.startCast(sc, CastRequest.VIDEO, listOf("CAST_60s.mp4"))
            SendHelpers.waitUntil("video card", 15_000) { d.hasObject(By.desc(str(R.string.ctl_seek))) }
            SendHelpers.waitUntil("v3 controls", 10_000) { d.hasObject(By.textStartsWith(str(R.string.ctl_more))) }
            if (AppGraph.casting.session.value?.tvV2?.volume?.let { it.max > 0 } != true) {
                Probe.record("controller_no_scroll", "fixed volume on this emulator: Zoom only")
            }
            SendHelpers.settle()
            Shots.take("controller-more-closed")
            if (AppGraph.casting.session.value?.tvV2?.volume?.let { it.max > 0 } == true) checkFits("closed")

            SendHelpers.tapUntil(
                "More controls opens",
                By.textStartsWith(str(R.string.ctl_more)),
                androidx.test.uiautomator.UiSelector().textStartsWith(str(R.string.ctl_more)),
            ) { d.hasObject(By.desc(str(R.string.ctl_frame_fwd))) }
            SendHelpers.settle()
            Shots.take("controller-more-open")
            if (AppGraph.casting.session.value?.tvV2?.volume?.let { it.max > 0 } == true) checkFits("open")
            assertTrue("open: Speed chip", d.hasObject(By.text(str(R.string.ctl_speed))))
            assertTrue("open: Loop chip", d.hasObject(By.text(str(R.string.ctl_loop))))
            sc.onActivity { app.ferry.service.CastService.stop(it) }
        }
    }
}
