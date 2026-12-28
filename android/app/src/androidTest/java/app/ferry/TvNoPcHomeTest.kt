package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.CastSinkImpl
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph17b, T9, H73): no PC reachable → the TV home says "Ready for your phone" with one card "Can't find your
 * PC" whose Try again has the focus; a cast from the phone is still received (loopback client to the TV's receiver).
 */
@RunWith(AndroidJUnit4::class)
class TvNoPcHomeTest {
    @Test
    fun readyForThePhoneWithoutAPc() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        AppGraph.prefs.manual = HostPort.parse("10.0.2.2:18799") // nothing listens there
        LaunchHelpers.launch().use { sc ->
            val t = TvHelpers(sc)
            SendHelpers.waitUntil("PC not found", 60_000) { AppGraph.connection.state.value is ConnectionState.NotFound }
            val ctx = Probe.context
            SendHelpers.waitText(ctx.getString(R.string.tv_ready_title))
            SendHelpers.waitText(ctx.getString(R.string.tv_pc_not_found))
            SendHelpers.waitUntil("Try again focused (focus=${t.vm.pcNotFoundFocus})", 10_000) { t.vm.pcNotFoundFocus == "try" }
            assertEquals(app.ferry.core.model.TvStateV2.SCREEN_PC_NOT_FOUND, app.ferry.ui.tv.TvStates.hub.snapshot().screen)
            SendHelpers.settle()
            Shots.take("tv-no-pc-home")

            // A cast from the phone still arrives (casting needs no PC, P9).
            val client = CastClient(AppGraph.httpClient(), HostPort("127.0.0.1", CastReceiverHost.PORT))
            val item = CastItem("http://127.0.0.1:1/nothing.jpg", "nothing.jpg", "image/jpeg", 1)
            runBlocking { client.cast(CastRequest(CastRequest.PHOTOS, "test phone", 5_000, 0, listOf(item))) }
            SendHelpers.waitUntil("cast shown", 10_000) { CastSinkImpl.show.value != null }
            Probe.record("no_pc_cast", CastSinkImpl.received.lastOrNull())
            assertTrue(CastSinkImpl.received.any { it.startsWith("cast photos") })
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("cast ended by Back", 10_000) { CastSinkImpl.show.value == null }
            SendHelpers.waitUntil("Try again focusable again (focus=${t.vm.pcNotFoundFocus})", 15_000) {
                if (t.vm.pcNotFoundFocus != "try") TvHelpers.pressRemote("up")
                t.vm.pcNotFoundFocus == "try"
            }
        }
    }

    /** 2.3 Ph54 (B613): phones and TVs can be looked into without a PC, and Back is the same card again. */
    @Test
    fun aPhoneCanBeLookedIntoWithoutAPc() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        AppGraph.prefs.manual = HostPort.parse("10.0.2.2:18799") // nothing listens there
        val peer = HostPort.parse(Probe.arg("peerP", "10.0.2.2:18775"))!!
        AppGraph.debugPeers = listOf(peer)
        try {
            LaunchHelpers.launch().use { sc ->
                val t = TvHelpers(sc)
                SendHelpers.waitUntil("PC not found", 60_000) { AppGraph.connection.state.value is ConnectionState.NotFound }
                SendHelpers.waitUntil("Try again focused (focus=${t.vm.pcNotFoundFocus})", 10_000) { t.vm.pcNotFoundFocus == "try" }
                SendHelpers.waitUntil("the phone has a card", 40_000) { app.ferry.ui.tv.TvLook.shown.any { it.device.address == peer } }
                val phone = PhoneRemote(t)
                assertEquals("the focus stays", "try", t.vm.pcNotFoundFocus)
                val at = app.ferry.ui.tv.TvLook.shown.indexOfFirst { it.device.address == peer }
                fun focused() = SendHelpers.hasFresh(androidx.test.uiautomator.By.focused(true).hasDescendant(androidx.test.uiautomator.By.text("Test phone")))
                phone.key("down")
                repeat(at) { phone.key("right") }
                SendHelpers.waitUntil("the phone's card", 10_000) { focused() }
                SendHelpers.settle()
                Shots.take("tv-no-pc-look")
                phone.key("ok")
                SendHelpers.waitUntil("its places", 30_000) {
                    t.screen() == app.ferry.ui.nav.Screen.TvExplorer && app.ferry.ui.tv.explorer.TvExplorerProbe.roots?.any { it.id == "photos" } == true
                }
                phone.key("back")
                SendHelpers.waitUntil("home", 10_000) { t.screen() is app.ferry.ui.nav.Screen.TvHome }
                SendHelpers.waitUntil("the same card", 10_000) { focused() }
            }
        } finally {
            AppGraph.debugPeers = emptyList()
        }
    }
}
