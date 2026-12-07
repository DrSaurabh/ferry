package app.ferry.ui.overlay

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import app.ferry.AppGraph
import app.ferry.ui.common.logDialog
import java.util.concurrent.CopyOnWriteArrayList

/** One button of a [FerryOverlay]: tap id, label, the `dialog choice=` it logs (null = none) and what it does. */
class OverlayButton(
    val id: String,
    val label: String,
    val choice: String? = null,
    val tag: String? = null,
    val onFocus: (Boolean) -> Unit = {},
    val onClick: () -> Unit,
)

/** An overlay on show: drawn by its root's [OverlayHost.Host], kept up to date by [FerryOverlay]. */
internal class OverlayEntry(val name: String) {
    var title by mutableStateOf<String?>(null)
    var body by mutableStateOf<String?>(null)
    var buttons by mutableStateOf<List<OverlayButton>>(emptyList())
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
    var tag by mutableStateOf<String?>(null)
    var dismiss: () -> Unit = {}
    var dismissChoice: String = "dismiss"
    /** Closed by the user's answer or [OverlayHost.closeAll]; it leaves the stack at once. */
    var closed = false
}

/** The overlays of one root (MainActivity's phone or TV root, the share activity). Main thread. */
class OverlayHostState {
    internal val stack = mutableStateListOf<OverlayEntry>()
}

/** The host of the root this composable is in (null: no host above, the overlay draws where it is called). */
val LocalOverlayHost = staticCompositionLocalOf<OverlayHostState?> { null }

/**
 * In-window overlays instead of dialogs (design §1.8, B13, M215, plan CP214): every [FerryOverlay] is drawn by the
 * [Host] at the root of the activity's own Compose tree, over the screen. Remote keys and the phone's injected keys
 * reach it like any other node (no dialog window). [closeAll] closes every open overlay through its dismiss path
 * (logged `dialog name= choice=closed_by_<reason>`) before a cast / `open` / `home` replaces the screen.
 */
object OverlayHost {
    private val hosts = CopyOnWriteArrayList<OverlayHostState>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Whether an overlay is open on any root (main thread): the screens' own key handlers then stand aside. */
    val anyOpen: Boolean get() = hosts.any { it.stack.isNotEmpty() }

    /** The name of the overlay on top (main thread), else null — `key focus=` (B20). */
    val topName: String? get() = hosts.lastOrNull { it.stack.isNotEmpty() }?.stack?.lastOrNull()?.name

    /** Tests (OverlayKeysTest, TvReachabilityTest): the tap id of the overlay button that has the focus, else null. */
    @Volatile var focusedButton: String? = null

    /** Closes every open overlay (and the TV Menu / About panel) with `choice=closed_by_<reason>`. Any thread. */
    fun closeAll(reason: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { closeAll(reason) }
            return
        }
        val choice = "closed_by_$reason"
        for (h in hosts) for (e in h.stack.toList().asReversed()) close(h, e, choice)
        if (AppGraph.isTv) {
            app.ferry.ui.tv.TvMenu.close(choice)
            app.ferry.ui.tv.TvMenu.closeAbout(choice)
        }
    }

    /** One overlay answered or dismissed: logged once, off the stack, then its action. */
    internal fun close(h: OverlayHostState?, e: OverlayEntry, choice: String?, action: () -> Unit = e.dismiss) {
        if (e.closed) return
        e.closed = true
        if (choice != null) logDialog(e.name, choice)
        h?.stack?.remove(e)
        action()
    }

    /**
     * The root of a window's UI: [content] with the open overlay on top. While an overlay is open the content cannot
     * take focus (the card traps it); when the last one closes, focus goes back to where it was (M215 (2)).
     */
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    fun Host(content: @Composable () -> Unit) {
        val state = remember { OverlayHostState() }
        DisposableEffect(state) {
            hosts += state
            onDispose { hosts -= state }
        }
        val back = remember { FocusRequester() }
        val open = state.stack.isNotEmpty()
        var wasOpen by remember { mutableStateOf(false) }
        LaunchedEffect(open) {
            if (wasOpen && !open && AppGraph.isTv) {
                withFrameNanos {}
                runCatching { back.requestFocus() } // focusRestorer: the element focused before the overlay
            }
            if (!open) focusedButton = null
            wasOpen = open
        }
        CompositionLocalProvider(LocalOverlayHost provides state) {
            Box(Modifier.fillMaxSize()) {
                val tv = AppGraph.isTv
                Box(if (tv) Modifier.fillMaxSize().focusRequester(back).focusRestorer().focusGroup() else Modifier.fillMaxSize()) { content() }
                state.stack.lastOrNull()?.let { e -> androidx.compose.runtime.key(e) { OverlayCard(state, e) } }
            }
        }
    }
}
