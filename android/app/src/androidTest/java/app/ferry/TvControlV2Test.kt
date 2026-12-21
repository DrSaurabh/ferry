package app.ferry

import android.content.Context
import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.model.CastItem
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.CastReceiverHost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph16): the TV control API v2 through a loopback client in the TV app (plan §3 Ph16, design §1.1, §1.3).
 * Starts with the PC not found: the phone's `key` right + ok open the address field, `text` types the PC's address
 * and `submit` saves it → the PC is found. Then on Home: `volume` up changes the level (or `volume_fixed` on a
 * fixed-volume image), `open` of PC-T's big.mp4 starts the player with `source=pc`, `seek_to`, `pause`, `key ok`,
 * `key back` = one level up, `open` photos + `next` + `shuffle`, `key home` returns home; `zoom` and `text` without a
 * field are ignored with their reasons; every control is logged `ctl.rx`. Ph17a (adapted): `zoom` on the player is
 * applied (in → 1.5, pan, fit); `zoom` on Home stays `ignored:not_zoomable`.
 */
@RunWith(AndroidJUnit4::class)
class TvControlV2Test {
    private var id = 1_000L
    private val client = CastClient(AppGraph.httpClient(), HostPort("127.0.0.1", CastReceiverHost.PORT))

    private fun ctl(c: ControlRequest): CastClient.Answer {
        val a = runBlocking { client.controlV2(c.copy(id = ++id)) }
        Probe.record("ctl", "${c.action} ${c.key ?: c.volume ?: c.kind ?: ""} → $a")
        return a
    }

    private fun state(): TvStateV2 = runBlocking { client.stateV2() }

    private fun waitState(what: String, timeoutMs: Long = 15_000, cond: (TvStateV2) -> Boolean) {
        var last: TvStateV2? = null
        try {
            SendHelpers.waitUntil(what, timeoutMs) { state().also { last = it }.let(cond) }
        } finally {
            Probe.record("state", "$what: $last")
        }
    }

    @Test
    fun phoneControlsTheTv() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        AppGraph.prefs.manual = HostPort.parse("10.0.2.2:18799") // nothing listens there
        LaunchHelpers.launch().use { sc ->
            val t = TvHelpers(sc)
            val vm = t.vm
            SendHelpers.waitUntil("cast receiver listening", 15_000) { CastReceiverHost.listening }
            SendHelpers.waitUntil("PC not found", 60_000) { AppGraph.connection.state.value is ConnectionState.NotFound }
            waitState("state pc_not_found") { it.screen == TvStateV2.SCREEN_PC_NOT_FOUND && it.api == app.ferry.core.cast.ControlV3.API && it.textField == null }
            assertEquals(BuildConfig.VERSION_NAME, state().app)
            assertEquals(CastClient.Answer.Ignored("no_text_field"), ctl(ControlRequest(ControlRequest.TEXT, text = "1.2.3.4")))

            // ---- key right + ok (injected) → the address field; text + submit → the PC is found.
            SendHelpers.waitUntil("Try again focused (${vm.pcNotFoundFocus})", 10_000) { vm.pcNotFoundFocus == "try" }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.KEY, key = "right")))
            SendHelpers.waitUntil("Enter address focused (${vm.pcNotFoundFocus})", 5_000) { vm.pcNotFoundFocus == "enter" }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.KEY, key = "ok")))
            SendHelpers.waitUntil("address field shown (draft=${vm.addressDraft})", 10_000) { vm.addressDraft != null }
            waitState("text field in the state") { it.textField?.label == "PC address" }
            val pc = Probe.pc
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.TEXT, text = pc)))
            SendHelpers.waitUntil("the phone's text is in the field (${vm.addressDraft})", 5_000) { vm.addressDraft == pc }
            waitState("state shows the typed value") { it.textField?.value == pc }
            SendHelpers.settle()
            Shots.take("tv-control-text")
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.TEXT, text = pc, submit = true)))
            SendHelpers.waitUntil("found after submit", 45_000) { AppGraph.connection.state.value is ConnectionState.Connected }
            assertEquals(HostPort.parse(pc), AppGraph.prefs.manual)
            waitState("state home") { it.screen == TvStateV2.SCREEN_HOME && it.kind == "idle" && it.source == "none" }
            t.waitOutbox("big.mp4", "photo1.jpg", "photo2.jpg", "photo3.jpg")

            // ---- Volume (M13).
            val vol = state().volume
            Probe.record("volume_before", vol)
            if (vol == null) {
                assertEquals(CastClient.Answer.Ignored("volume_fixed"), ctl(ControlRequest(ControlRequest.VOLUME, volume = "up")))
            } else {
                val am = Probe.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.setStreamVolume(AudioManager.STREAM_MUSIC, vol.max / 2, 0)
                val before = state().volume!!.level
                assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.VOLUME, volume = "up")))
                waitState("volume up") { (it.volume?.level ?: -1) > before }
                assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.VOLUME, volume = "down")))
                waitState("volume down") { (it.volume?.level ?: 99) == before }
            }
            assertTrue(SendHelpers.logged("volume action=up"))

            // ---- open: an outbox video from the PC (not a cast) → player, source=pc.
            val api = (AppGraph.connection.state.value as ConnectionState.Connected).api
            val files = vm.outbox.value!!.files
            fun item(name: String, mime: String): CastItem {
                val f = files.first { it.name == name }
                return CastItem(api.absoluteUrl(f.url), f.name, mime, f.size)
            }
            assertEquals(CastClient.Answer.Ignored("no_player"), ctl(ControlRequest(ControlRequest.SEEK_TO, positionMs = 1_000)))
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.OPEN, kind = "video", items = listOf(item("big.mp4", "video/mp4")), source = "pc")))
            SendHelpers.waitUntil("player on screen", 10_000) { t.screen() is Screen.TvPlayer }
            waitState("player playing, source=pc", 30_000) { it.screen == "player" && it.source == "pc" && it.kind == "video" && it.playing && it.positionMs > 1_000 }
            assertEquals("big.mp4", state().title)
            SendHelpers.settle()
            Shots.take("tv-control-open-video")
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.SEEK_TO, positionMs = 60_000)))
            waitState("seek_to 60 s") { it.positionMs >= 59_000 }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.PAUSE)))
            waitState("paused") { !it.playing }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.KEY, key = "ok"))) // injected OK = Play/Pause
            waitState("OK from the phone plays") { it.playing }
            // Ph17a (adapted): the player is zoomable now (was ignored:not_zoomable in Ph16); Home is not.
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.ZOOM, zoom = "in")))
            waitState("zoom 1.5 from the phone") { it.zoom.zoomable && it.zoom.level == 1.5 && it.playing }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.ZOOM, panDx = 0.1)))
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.ZOOM, zoom = "fit")))
            waitState("zoom fit") { it.zoom.level == 1.0 }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.KEY, key = "back")))
            SendHelpers.waitUntil("back = one level up (Home)", 10_000) { t.screen() is Screen.TvHome }
            waitState("state home after back") { it.screen == TvStateV2.SCREEN_HOME }
            assertEquals(CastClient.Answer.Ignored("not_zoomable"), ctl(ControlRequest(ControlRequest.ZOOM, zoom = "in")))

            // ---- open photos at photo2 as a slideshow; next; shuffle flag; home.
            val photos = listOf("photo1.jpg", "photo2.jpg", "photo3.jpg").map { item(it, "image/jpeg") }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.OPEN, kind = "photos", items = photos, start = 1, intervalMs = 10_000, source = "pc")))
            waitState("viewer at photo2") { it.screen == "viewer" && it.source == "pc" && it.index == 1 && it.count == 3 && it.playing }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.NEXT)))
            waitState("next") { it.index == 2 }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.SHUFFLE, on = true)))
            waitState("shuffle stored") { it.shuffle }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.KEY, key = "home")))
            SendHelpers.waitUntil("home from the phone", 10_000) { t.screen() is Screen.TvHome && t.stackSize() == 1 }
            waitState("state home after home") { it.screen == TvStateV2.SCREEN_HOME }

            // ---- every control logged on the TV (M18).
            assertTrue(SendHelpers.logged("ctl.rx id=${id - 1} action=shuffle result=applied") || SendHelpers.logged("action=shuffle result=applied"))
            assertTrue(SendHelpers.logged("result=ignored:not_zoomable"))
            assertTrue(SendHelpers.logged("zoom level=1.5 src=phone"))
        }
    }
}
