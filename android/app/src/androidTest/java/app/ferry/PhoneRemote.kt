package app.ferry

import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.ui.overlay.OverlayHost
import app.ferry.ui.tv.CastReceiverHost
import kotlinx.coroutines.runBlocking

/**
 * Ph22b: the phone as the TV's remote, through the TV control API as the phone sends it (`key` actions, CP236) —
 * no emulator key path, so no lost D-pad keys. Plus a photo cast from "the phone" and the overlay state the
 * overlay tests read. TV suite only; the TV must be connected to the PC (outbox fixtures).
 */
class PhoneRemote(private val t: TvHelpers) {
    val client: CastClient

    init {
        SendHelpers.waitUntil("cast receiver listening", 10_000) { CastReceiverHost.listening }
        client = CastClient(AppGraph.httpClient(), HostPort("127.0.0.1", CastReceiverHost.PORT))
    }

    /** One `key` action (up/down/left/right/ok/back/menu/home); the TV answers at once and works on the main thread. */
    fun key(k: String) {
        val r = runBlocking { client.controlV2(ControlRequest(ControlRequest.KEY, key = k)) }
        Probe.record("phone_key", "$k → $r (top=${top()} button=${OverlayHost.focusedButton})")
        Thread.sleep(500)
    }

    /** The overlay on top (its name), else null. */
    fun top(): String? = t.main { OverlayHost.topName }

    /** A photo cast from "the phone" (photo1.jpg of the PC's outbox). */
    fun castPhoto(name: String = "photo1.jpg") {
        val api = (AppGraph.connection.state.value as ConnectionState.Connected).api
        val f = t.vm.outbox.value!!.files.first { it.name == name }
        val item = CastItem(api.absoluteUrl(f.url), f.name, "image/jpeg", f.size)
        runBlocking { client.cast(CastRequest(CastRequest.PHOTOS, "CI phone", 5_000, 0, listOf(item))) }
    }

    /** One playback action as the phone's Remote sends it (`toggle`, `play`, `pause`, …); returns the TV's answer. */
    fun control(action: String): String {
        val r = runBlocking { client.controlV2(ControlRequest(action)) }
        Probe.record("phone_control", "$action → $r (top=${top()})")
        return r.toString()
    }

    fun stopCast() {
        runCatching { runBlocking { client.controlV2(ControlRequest(ControlRequest.STOP)) } }
    }

    companion object {
        /** `key` lines are Detailed (B20): on for the overlay classes. */
        fun detailedLog(on: Boolean) {
            AppGraph.prefs.logDetailed = on
        }
    }
}
