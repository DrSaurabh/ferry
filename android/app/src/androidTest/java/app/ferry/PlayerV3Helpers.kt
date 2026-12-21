package app.ferry

import androidx.test.core.app.ActivityScenario
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.model.CastItem
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.PlayerHost
import app.ferry.ui.tv.TvPlayerState
import kotlinx.coroutines.runBlocking

/**
 * Ph29a (TV suite): the phone's control v3 through a loopback client in the TV app, on PC-D's 30 fps
 * `frame-counter.mp4` (opened with the phone's `open`, so no remote navigation is needed).
 */
class PlayerV3Helpers {
    private var id = 7_000L
    private val client = CastClient(AppGraph.httpClient(), HostPort("127.0.0.1", CastReceiverHost.PORT))

    fun ctl(c: ControlRequest): CastClient.Answer {
        val a = runBlocking { client.controlV2(c.copy(id = ++id)) }
        Probe.record("ctl", "${c.action} level=${c.level} dir=${c.dir} value=${c.value} op=${c.op} a=${c.aMs} b=${c.bMs} → $a")
        return a
    }

    fun state(): TvStateV2 = runBlocking { client.stateV2() }

    fun waitState(what: String, timeoutMs: Long = 15_000, cond: (TvStateV2) -> Boolean) {
        var last: TvStateV2? = null
        try {
            SendHelpers.waitUntil(what, timeoutMs) { state().also { last = it }.let(cond) }
        } finally {
            Probe.record("state", "$what: $last")
        }
    }

    /** Launches the TV on PC-D and plays frame-counter.mp4 (playing, first frame drawn); [block] gets the player. */
    fun withClip(block: (TvHelpers, PlayerHost, ActivityScenario<MainActivity>) -> Unit) {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        AppGraph.prefs.logDetailed = true // `frame` is a Detailed event
        val pcD = Probe.arg("pcD", "10.0.2.2:18770")
        AppGraph.prefs.manual = HostPort.parse(pcD)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitUntil("connected to PC-D", 30_000) {
                (AppGraph.connection.state.value as? ConnectionState.Connected)?.api?.base?.toString()?.endsWith(":18770") == true
            }
            SendHelpers.waitUntil("cast receiver listening", 15_000) { CastReceiverHost.listening }
            val t = TvHelpers(sc)
            t.waitOutbox(CLIP)
            val api = (AppGraph.connection.state.value as ConnectionState.Connected).api
            val f = t.vm.outbox.value!!.files.first { it.name == CLIP }
            val item = CastItem(api.absoluteUrl(f.url), f.name, "video/mp4", f.size)
            check(ctl(ControlRequest(ControlRequest.OPEN, kind = "video", items = listOf(item), source = "pc")) == CastClient.Answer.Applied)
            SendHelpers.waitUntil("player on screen", 10_000) { t.screen() is Screen.TvPlayer }
            SendHelpers.waitUntil("player host set", 10_000) { TvPlayerState.host != null }
            val host = checkNotNull(TvPlayerState.host)
            SendHelpers.waitUntil("first frame", 30_000) { SendHelpers.logged("play event=first_frame") }
            SendHelpers.waitUntil("playing", 30_000) { t.main { host.player.isPlaying } }
            waitState("api 3, player") { it.api == 3 && it.screen == TvStateV2.SCREEN_PLAYER }
            block(t, host, sc)
        }
    }

    companion object {
        const val CLIP = "frame-counter.mp4"
        const val FRAME_US = 33_333L
    }
}
