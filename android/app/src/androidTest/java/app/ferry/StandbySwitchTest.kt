package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.model.ControlRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.service.TvStandbyService
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.TvMenu
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph29c; M201, M243, design §5.4): the standby listener starts with Ferry on a real TV and keeps the
 * control server after Ferry leaves the screen; then `state` answers `foreground:false` and every other request
 * `409 not_in_front`. The TV Settings row "Let my phone open Ferry on this TV" (Home menu, reached with the
 * remote's keys, B366) switches it off (service stopped, `standby state=stop reason=switch`) and on again.
 */
@RunWith(AndroidJUnit4::class)
class StandbySwitchTest {
    private val client = CastClient(AppGraph.httpClient(), HostPort("127.0.0.1", CastReceiverHost.PORT))

    @Test
    fun standbyKeepsTheServerAndTheSwitchStopsIt() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            t.waitFocus("a card focused", 20_000) { t.current != null }
            SendHelpers.waitUntil("standby service running", 10_000) { TvStandbyService.running }
            SendHelpers.waitUntil("cast receiver listening", 10_000) { CastReceiverHost.listening }
            assertTrue(SendHelpers.logged("standby state=start reason=activity"))
            assertTrue(AppGraph.prefs.tvOpenedOnce)
            assertEquals(true, runBlocking { client.stateV2() }.foreground)

            // Menu › "Let my phone open Ferry on this TV: On" (last row of the Home menu) → OK → Off.
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            assertEquals(listOf("wrong", "about", "standby", "name"), TvMenu.openItems)
            repeat(2) { i ->
                t.key(KeyEvent.KEYCODE_DPAD_DOWN)
                SendHelpers.waitUntil("row ${i + 1} selected", 3_000) { TvMenu.selected.value == i + 1 }
            }
            SendHelpers.settle()
            Shots.take("tv-menu-standby-on")
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("switch off", 5_000) { !AppGraph.prefs.tvStandby && !TvMenu.standbyOn.value }
            SendHelpers.waitUntil("standby service stopped", 10_000) { !TvStandbyService.running }
            assertTrue(SendHelpers.logged("standby state=stop reason=switch"))
            SendHelpers.settle()
            Shots.take("tv-menu-standby-off")
            // Ferry is on screen: the activity still holds the receiver.
            assertTrue(CastReceiverHost.listening)
            Probe.record("standby_switch", "off: service stopped, receiver kept by the activity")

            // On again (the default), the menu shows On; Back closes the menu.
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("switch on", 5_000) { AppGraph.prefs.tvStandby && TvMenu.standbyOn.value }
            SendHelpers.waitUntil("standby service running again", 10_000) { TvStandbyService.running }
            assertTrue(SendHelpers.logged("standby state=start reason=switch"))
            t.key(KeyEvent.KEYCODE_BACK)
            SendHelpers.waitUntil("menu closed", 5_000) { TvMenu.open.value == null }
        }
        // Ferry left the screen: the standby listener still answers, but only state (foreground:false) and front.
        SendHelpers.waitUntil("not in front", 10_000) { !CastReceiverHost.inFront }
        assertTrue("the standby listener keeps the server", CastReceiverHost.serverRunning)
        val st = runBlocking { client.stateV2() }
        assertEquals(false, st.foreground)
        assertEquals(3, st.api)
        assertEquals(CastClient.Answer.Ignored("not_in_front"), runBlocking { client.controlV2(ControlRequest(ControlRequest.KEY, id = 1, key = "up")) })
        Probe.record("standby_background", "state foreground=false, key → ignored:not_in_front")
    }
}
