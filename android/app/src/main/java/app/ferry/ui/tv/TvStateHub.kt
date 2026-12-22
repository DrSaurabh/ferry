package app.ferry.ui.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import app.ferry.AppGraph
import app.ferry.BuildConfig
import app.ferry.core.model.TvStateV2

/**
 * TV state v2 (design §1.3, plan CP119): every TV screen publishes its part while it is visible
 * ([publish] on show / on change, [clear] on dispose); `GET /api/v1/state` answers [snapshot] from a @Volatile field
 * (never waits for the main thread). The most recently shown part is the screen on top; a cast from the phone, while
 * one is on screen, overrides it ([snapshot]'s `cast`). [globals] adds what every answer carries (api, app, device,
 * volume, caps, text field, time). Pure Kotlin (`TvStateHubTest`).
 */
class TvStateHub(private val globals: (TvStateV2) -> TvStateV2 = { it }) {
    private val parts = LinkedHashMap<String, TvStateV2>() // guarded by this; insertion order = order shown
    @Volatile private var top: TvStateV2? = null

    /** [owner]'s part; a new owner goes on top, an existing one is updated where it is. */
    fun publish(owner: String, part: TvStateV2) = synchronized(this) {
        parts[owner] = part
        top = parts.values.last()
    }

    fun clear(owner: String) = synchronized(this) {
        parts.remove(owner)
        top = parts.values.lastOrNull()
    }

    /** The state to answer; [cast] = the phone's cast on screen (it covers every other screen, `TvRoot`). */
    fun snapshot(cast: TvStateV2? = null): TvStateV2 = globals(cast ?: top ?: TvStateV2())
}

/** The app's hub and the composable that publishes a screen's part. */
object TvStates {
    val hub = TvStateHub { s ->
        val h = TvPlayerState.host
        val video = h != null && s.kind == app.ferry.core.model.CastRequest.VIDEO
        s.copy(
            api = app.ferry.core.cast.ControlV3.API, // Ph29a: every v3 action is applied (`front` from Ph29c)
            // state v3 (design §5.3): the video player's speed / loop / frame interval; the Menu or About on show
            speed = if (video) h!!.speedNow else s.speed,
            loop = if (video) h!!.loopNow else s.loop,
            frameMs = if (video) h!!.frameMsNow ?: h.frameMsGuess() else s.frameMs,
            overlay = s.overlay ?: when {
                TvMenu.about.value -> "about"
                TvMenu.open.value != null -> "menu"
                else -> null
            },
            foreground = true, // M201 (Ph29c): this snapshot is only answered while Ferry is in front (CastSinkImpl.state)
            app = BuildConfig.VERSION_NAME, // M25-C8
            device = AppGraph.deviceName, // M25-C15
            volume = TvVolume.state(),
            caps = TvCaps.info(),
            textField = TvTextTargets.info(),
            timeMs = System.currentTimeMillis(),
        )
    }

    /** While this composable is shown, [part] is [owner]'s state (re-published whenever [part] changes). */
    @Composable
    fun Publish(owner: String, part: TvStateV2) {
        DisposableEffect(owner) { onDispose { hub.clear(owner) } }
        DisposableEffect(part) {
            hub.publish(owner, part)
            onDispose { }
        }
    }
}
