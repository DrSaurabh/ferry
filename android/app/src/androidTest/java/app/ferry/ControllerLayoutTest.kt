package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.core.model.CastRequest
import app.ferry.core.HostPort
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.CastSinkImpl
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph18 (M20, U1, R11): at 360×800 dp (density set so the 1080-px-wide emulator is 360 dp wide) the controller with a
 * video playing fits without scrolling (the Browse button, its last element, is fully on screen and the pad keeps a
 * usable height); the TV-side buttons carry their TV labels; the phone's Back leaves the controller, does not stop
 * playback and is never sent to the TV.
 */
@RunWith(AndroidJUnit4::class)
class ControllerLayoutTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private fun str(id: Int) = ctx.getString(id)

    @After fun resetDensity() {
        SendHelpers.shell("wm density reset")
    }

    @Test
    fun fitsAt360x800WithAVideoPlaying() {
        val widthPx = SendHelpers.shell("wm size").substringAfterLast(":").trim().substringBefore("x").toIntOrNull() ?: 1080
        SendHelpers.shell("wm density ${widthPx * 160 / 360}")
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.lastTv = CastHelpers.loopback
        AppGraph.prefs.lastTvName = "Loopback TV"
        CastHelpers.launchLoopback().use { sc ->
            PhoneNav.waitSend(sc)
            PhoneNav.tapTab(sc, app.ferry.ui.nav.Tab.Tv) // Ph23: the TV tab
            PhoneNav.waitScreen(sc, Screen.Controller)
            SendHelpers.waitText(str(R.string.browse_from_phone), 15_000)
            d.pressBack() // Browse closes
            CastHelpers.startCast(sc, CastRequest.VIDEO, listOf("CAST_60s.mp4"))
            SendHelpers.waitUntil("video card", 15_000) { d.hasObject(By.desc(str(R.string.ctl_seek))) }
            SendHelpers.settle()
            Shots.take("controller-360x800-video")
            val dm = ctx.resources.displayMetrics
            Probe.record("controller_layout_dp", "${dm.widthPixels / dm.density} x ${dm.heightPixels / dm.density}")
            val browse = d.wait(androidx.test.uiautomator.Until.findObject(By.text(str(R.string.ctl_browse))), 5_000)
            checkNotNull(browse) { "Browse button not on screen" }
            val b = browse.visibleBounds
            val minText = (12 * dm.density).toInt()
            assertTrue("Browse (the last element) fully visible, no scroll needed: $b in ${d.displayHeight}", b.bottom <= d.displayHeight && b.height() >= minText)
            val pad = d.findObject(By.desc(str(R.string.ctl_pad)))
            checkNotNull(pad) { "no touch pad" }
            assertTrue("pad keeps a usable height: ${pad.visibleBounds}", pad.visibleBounds.height() >= (90 * dm.density).toInt())
            for (label in listOf(R.string.ctl_tv_back, R.string.ctl_ferry_home, R.string.ctl_tv_menu)) {
                assertTrue("TV-labelled button ${str(label)}", d.hasObject(By.text(str(label))))
            }
            // The phone's Back: leaves the controller, the TV keeps playing, nothing is sent.
            d.pressBack()
            PhoneNav.waitSend(sc, "phone Back leaves the controller (→ Send, Ph23)")
            Thread.sleep(1_500)
            assertTrue("TV still playing", CastHelpers.tv.playing)
            assertTrue("no back key sent", CastSinkImpl.received.none { it.startsWith("control key") || it == "control stop" })
            sc.onActivity { app.ferry.service.CastService.stop(it) }
        }
    }
}
