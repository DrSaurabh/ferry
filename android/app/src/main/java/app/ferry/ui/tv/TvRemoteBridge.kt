package app.ferry.ui.tv

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import app.ferry.AppGraph
import app.ferry.MainActivity
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ControlResult
import app.ferry.ui.nav.Screen
import java.lang.ref.WeakReference

/**
 * The phone as the TV's remote (design §1.4, M6, plan CP117): `key` up/down/left/right/ok/menu/rewind/ff become key
 * events dispatched into MainActivity on the main thread (`MainActivity.injectKey`, the same path as the remote's
 * keys, so they work everywhere in Ferry [H62]); `back` = the back dispatcher (as the phone's Back, H69); `home` =
 * Ferry's TV home (never the Fire TV launcher). `open` (PC outbox items, [H63]) shows the outbox player / viewer.
 * Answers at once; the work is posted to the main thread.
 */
object TvRemoteBridge {
    @Volatile private var activity: WeakReference<MainActivity>? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** MainActivity.onStart / onStop. */
    fun attach(a: MainActivity) {
        activity = WeakReference(a)
    }

    fun detach(a: MainActivity) {
        if (activity?.get() === a) activity = null
    }

    private fun foreground(): MainActivity? = activity?.get()

    /** Key codes of the `key` values that are injected as keys (M6). */
    fun keyCode(key: String): Int? = when (key) {
        "up" -> KeyEvent.KEYCODE_DPAD_UP
        "down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "ok" -> KeyEvent.KEYCODE_DPAD_CENTER
        "menu" -> KeyEvent.KEYCODE_MENU
        "rewind" -> KeyEvent.KEYCODE_MEDIA_REWIND
        "ff" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        else -> null
    }

    fun key(key: String): ControlResult {
        val a = foreground() ?: return ControlResult.ignored(ControlResult.NOT_FOREGROUND)
        if (!AppGraph.isTv) return ControlResult.APPLIED // debug loopback on a phone (B184): the phone's own screens are not the TV's
        when (key) {
            "back" -> main.post { a.onBackPressedDispatcher.onBackPressed() }
            "home" -> main.post { home(a, "home from the phone") }
            else -> {
                val code = keyCode(key) ?: return ControlResult.ignored(ControlResult.NOT_FOREGROUND)
                main.post { a.injectKey(code) }
            }
        }
        return ControlResult.APPLIED
    }

    /** `stop` for an outbox player / viewer: back to Ferry's home (a cast's stop is `CastSinkImpl.stop`). */
    fun stopScreen(): ControlResult {
        val a = foreground() ?: return ControlResult.ignored(ControlResult.NOT_FOREGROUND)
        main.post { home(a, "stop from the phone") }
        return ControlResult.APPLIED
    }

    private fun home(a: MainActivity, why: String) {
        app.ferry.ui.overlay.OverlayHost.closeAll("home") // B13
        CastSinkImpl.stop(why)
        val nav = a.nav ?: return
        if (nav.stack.size > 1 || nav.current != Screen.TvHome) nav.replaceAll(Screen.TvHome)
    }

    /** Tests: the last `open` taken (the loopback phone has no TV screens to look at). */
    @Volatile var lastOpen: ControlRequest? = null

    /** B14 (Ph35): the same key as the TV's own Browse PC and home rows; null = the phone sent no date (a 2.1 phone). */
    private fun resumeKeyOf(i: app.ferry.core.model.CastItem): String? =
        i.mtimeMs?.let { app.ferry.player.ResumeRule.key(i.name, i.size, it) }

    /**
     * `open` [H63]: PC outbox items on the TV, not a cast (the phone leaving does not stop it): video → the player,
     * photos → the viewer at [ControlRequest.start] (a slideshow when `interval_ms` is given), document → the
     * document screen (Ph17b) with the item at `start`.
     */
    fun open(c: ControlRequest): ControlResult {
        val a = foreground() ?: return ControlResult.ignored(ControlResult.NOT_FOREGROUND)
        val items = c.items.orEmpty()
        val start = (c.start ?: 0).coerceIn(0, (items.size - 1).coerceAtLeast(0))
        val screen = when (c.kind) {
            CastRequest.VIDEO -> Screen.TvPlayer(items[start].name, items[start].url, resumeKeyOf(items[start]), list = items.map { PlayItem(it.name, it.url, resumeKeyOf(it)) }, index = start) // B17
            CastRequest.PHOTOS -> Screen.TvViewer(items.map { DateLine.photoOf(it) }, start, slideshow = c.intervalMs != null)
            CastRequest.DOCUMENT -> Screen.TvDoc.of(items[start].name, items[start].url) // Ph30: .epub → the book reader
            else -> return ControlResult.ignored(ControlResult.NO_PLAYER)
        }
        lastOpen = c
        if (!AppGraph.isTv) return ControlResult.APPLIED // debug loopback on a phone (B184)
        main.post {
            app.ferry.ui.overlay.OverlayHost.closeAll("open") // B13: the opened item replaces what was on show
            CastSinkImpl.stop("open from the phone")
            val nav = a.nav ?: return@post
            if (nav.stack.size > 1) nav.replaceAll(Screen.TvHome)
            nav.push(screen)
            AppGraph.log("tv", "open ${c.kind} ×${items.size} from ${c.source ?: "pc"} at $start")
        }
        return ControlResult.APPLIED
    }
}
