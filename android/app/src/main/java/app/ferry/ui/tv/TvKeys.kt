package app.ferry.ui.tv

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState

/**
 * Remote keys for the full-screen TV screens (Player, Viewer/Slideshow; design §5.2/§5.3: "the player screen handles
 * these keys itself"). They are taken in `MainActivity.dispatchKeyEvent` before the view tree (B74), so they never
 * depend on which Compose node or `PlayerView` child holds focus (plan §6 Ph8b risk: key delivery through
 * `PlayerView`). Back is never taken here: each screen's `BackHandler` handles it. Main thread only.
 */
object TvKeys {
    private var handler: ((KeyEvent) -> Boolean)? = null

    /** Who sends the key being dispatched: `remote`, or `phone` while `MainActivity.injectKey` runs (M18 `key src=`). */
    @Volatile var lastSource = "remote"

    /** Key-down events that reached Ferry's window (tests: tell a lost emulator key from a wrong reaction). */
    val downs = java.util.concurrent.atomic.AtomicInteger()

    /** Called by MainActivity for every key event; true = consumed. */
    fun dispatch(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK) return false
        return handler?.invoke(e) ?: false
    }

    /** While this composable is shown, [onKey] gets the remote's keys first. */
    @Composable
    fun Handle(onKey: (KeyEvent) -> Boolean) {
        val current = rememberUpdatedState(onKey)
        DisposableEffect(Unit) {
            val h: (KeyEvent) -> Boolean = { current.value(it) }
            handler = h
            onDispose { if (handler === h) handler = null }
        }
    }

    /** Repeats of the key being held (key code → repeat count of its last key-down), for the release line. */
    private val held = HashMap<Int, Int>()

    /** What has the keys now (`key focus=`, B20): the overlay on top, the Menu / About panel, else the screen. */
    fun focusName(): String = app.ferry.ui.overlay.OverlayHost.topName
        ?: when {
            TvMenu.about.value -> "tv_about"
            TvMenu.open.value != null -> "tv_menu"
            else -> app.ferry.ui.common.TapLog.screen
        }

    /**
     * B20, M215 (3): `key code= src= focus=` once per key-down (repeats are not logged one by one) and once at the
     * release with `repeat=<n>`. Main thread (MainActivity.dispatchKeyEvent).
     */
    fun log(e: KeyEvent) {
        val code = KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_").lowercase()
        when (e.action) {
            KeyEvent.ACTION_DOWN -> {
                if (e.repeatCount == 0) {
                    app.ferry.AppGraph.detailed("key", "code" to code, "src" to lastSource, "focus" to focusName())
                }
                held[e.keyCode] = e.repeatCount
            }
            KeyEvent.ACTION_UP -> {
                val n = held.remove(e.keyCode) ?: 0
                app.ferry.AppGraph.detailed("key", "code" to code, "src" to lastSource, "focus" to focusName(), "repeat" to n)
            }
        }
    }

    /** OK on the remote / Enter on a keyboard. */
    fun isOk(code: Int) = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
}
