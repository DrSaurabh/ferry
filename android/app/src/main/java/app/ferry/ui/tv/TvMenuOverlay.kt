package app.ferry.ui.tv

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.ui.common.TapLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import app.ferry.ui.theme.FerryTokens

/** The TV Menu's items (design §3 [H68], M22); About arrived with the About panel (Ph19, CP145 [E5]). */
enum class TvMenuItem(val id: String) {
    ZOOM("zoom"), SPEED("speed"),
    // Ph29a (M228, R23, R24): the video player's frame mode, playback speed and A–B loop.
    FRAME("frame"), PLAY_SPEED("play_speed"), LOOP_START("loop_start"), LOOP_END("loop_end"), LOOP_CLEAR("loop_clear"), SHUFFLE("shuffle"), DATE("date"), SORT("sort"), SLIDESHOW("slideshow"), WRONG("wrong"), ABOUT("about"),
    // Ph29c (M243): TV Settings row "Let my phone open Ferry on this TV: On|Off" (Home menu, after About; B366).
    STANDBY("standby"),
    // 2.3 Ph53 (B2): "This TV's name" (Home, also without a PC).
    NAME("name"),
    // 2.3 Ph54 (design §4.3): Home, on a card of From other devices; always first.
    SEND("send_file"),
    // Ph30 (design §5.5): the book reader's text size (80–200 %, ←/→ or OK); 2.3 Ph56: its chapter list.
    TEXT_SIZE("text_size"), CHAPTERS("chapters"),
}

/** Which screen the Menu is opened on (M22's groups). */
enum class TvMenuKind { VIDEO, PHOTOS, PDF, TEXT, HOME, CAST, PC_NOT_FOUND, EXPLORER, BOOK }

/** M22's items per screen, Zoom first (it gets the focus). Pure (`TvMenuItemsTest`). */
object TvMenuItems {
    fun forScreen(kind: TvMenuKind): List<TvMenuItem> = when (kind) {
        TvMenuKind.VIDEO -> listOf(
            TvMenuItem.ZOOM, TvMenuItem.FRAME, TvMenuItem.PLAY_SPEED, TvMenuItem.LOOP_START, TvMenuItem.LOOP_END,
            TvMenuItem.LOOP_CLEAR, TvMenuItem.WRONG, TvMenuItem.ABOUT,
        )
        TvMenuKind.PHOTOS -> listOf(TvMenuItem.ZOOM, TvMenuItem.SPEED, TvMenuItem.SHUFFLE, TvMenuItem.DATE, TvMenuItem.WRONG, TvMenuItem.ABOUT)
        TvMenuKind.PDF -> listOf(TvMenuItem.ZOOM, TvMenuItem.WRONG, TvMenuItem.ABOUT)
        TvMenuKind.TEXT -> listOf(TvMenuItem.TEXT_SIZE, TvMenuItem.WRONG, TvMenuItem.ABOUT) // 2.3 Ph56: pages like a book's
        TvMenuKind.CAST -> listOf(TvMenuItem.WRONG, TvMenuItem.ABOUT)
        TvMenuKind.PC_NOT_FOUND -> listOf(TvMenuItem.WRONG, TvMenuItem.ABOUT, TvMenuItem.NAME)
        // Ph29c (M243, B366): the TV's one setting sits after About on the Home menu (OK switches it on/off).
        TvMenuKind.HOME -> listOf(TvMenuItem.WRONG, TvMenuItem.ABOUT, TvMenuItem.STANDBY, TvMenuItem.NAME)
        // Ph28a (design §4.4): Sort (Name/Date), Slideshow this folder, Feedback (+ About, M22).
        TvMenuKind.EXPLORER -> listOf(TvMenuItem.SORT, TvMenuItem.SLIDESHOW, TvMenuItem.WRONG, TvMenuItem.ABOUT)
        // Ph30 (design §5.5): Text size first (it gets the focus), as Zoom on the other screens.
        TvMenuKind.BOOK -> listOf(TvMenuItem.TEXT_SIZE, TvMenuItem.CHAPTERS, TvMenuItem.WRONG, TvMenuItem.ABOUT)
    }

    /** Up / Down in the menu: no wrap-around. */
    fun move(selected: Int, count: Int, down: Boolean): Int =
        if (count <= 0) 0 else (selected + if (down) 1 else -1).coerceIn(0, count - 1)
}

/**
 * The TV Menu (☰) over viewer / player / home (design §3 [H68], M22, L4). The screen on show registers its items
 * with [Items]; the Menu key ([dispatch], called by `MainActivity` before the screens' keys, so it works on every
 * screen and for the phone's injected `menu`) opens / closes it. While it is open, Up / Down move the highlight, OK
 * picks, every other key is swallowed (the screen underneath does not move) and Back closes it ([Overlay]'s
 * `BackHandler`, added when the menu opens, so it comes first). No Compose focus is involved, so the menu behaves the same for the
 * remote and for injected keys. "Feedback" writes `wrong screen=<screen>` and shows "Noted".
 */
object TvMenu {
    /** One screen's menu: its log name, items, labels (with the current value) and what a pick does. */
    class Reg(
        val screen: String,
        val kind: TvMenuKind,
        val label: (TvMenuItem) -> String?,
        val onPick: (TvMenuItem) -> Unit,
        /** ←/→ on a row (Speed, R23): true = taken. */
        val adjust: (TvMenuItem, Int) -> Boolean = { _, _ -> false },
        /** An item for what has the focus now, before the others; asked when the menu opens. */
        val first: () -> TvMenuItem? = { null },
    ) {
        var items = TvMenuItems.forScreen(kind)
            private set

        fun refresh() { items = listOfNotNull(first()) + TvMenuItems.forScreen(kind) }
    }

    private val regs = CopyOnWriteArrayList<Reg>()

    /** The open menu (null = closed) and its highlighted row. */
    val open = MutableStateFlow<Reg?>(null)
    val selected = MutableStateFlow(0)
    /** "Noted" after Feedback (shown 5 s: two short sentences since 2.3). */
    val noted = MutableStateFlow(0)
    /** M243: the switch "Let my phone open Ferry on this TV" as shown in the menu (refreshed when the menu opens). */
    val standbyOn = MutableStateFlow(true)

    /** Menu › About (Ph19, A2): the About panel is on show; Back (or Menu) closes it, other keys do nothing. */
    val about = MutableStateFlow(false)

    /** Tests: the items of the open menu (ids), else empty. */
    val openItems: List<String> get() = open.value?.items?.map { it.id }.orEmpty()
    @Volatile var notedShown = false

    private fun top(): Reg? = regs.lastOrNull()

    @Composable
    fun Items(
        screen: String,
        kind: TvMenuKind,
        label: (TvMenuItem) -> String? = { null },
        adjust: (TvMenuItem, Int) -> Boolean = { _, _ -> false },
        first: () -> TvMenuItem? = { null },
        onPick: (TvMenuItem) -> Unit = {},
    ) {
        val pick by rememberUpdatedState(onPick)
        val lab by rememberUpdatedState(label)
        val adj by rememberUpdatedState(adjust)
        DisposableEffect(screen, kind) {
            val r = Reg(screen, kind, { lab(it) }, { pick(it) }, { i, d -> adj(i, d) }, first)
            regs += r
            onDispose {
                regs -= r
                if (open.value === r) close("screen_left")
            }
        }
    }

    fun close(why: String) {
        if (open.value != null) {
            AppGraph.log("tv", "menu closed ($why)")
            app.ferry.ui.common.logDialog("tv_menu", why)
        }
        open.value = null
    }

    private fun show(r: Reg) {
        r.refresh()
        selected.value = 0 // Zoom (or the only item) first and focused (M22)
        standbyOn.value = AppGraph.prefs.tvStandby
        open.value = r
        AppGraph.event("dialog", "name" to "tv_menu", "shown" to 1) // a dialog, not a screen (G3 would see A → B → A)
        AppGraph.log("tv", "menu on ${r.screen}: ${r.items.joinToString { it.id }}")
    }

    /** MainActivity, every key on the TV (main thread): true = the menu took it. Back is never taken here. */
    fun dispatch(e: KeyEvent): Boolean {
        val code = e.keyCode
        if (code == KeyEvent.KEYCODE_BACK) return false
        val down = e.action == KeyEvent.ACTION_DOWN
        val first = down && e.repeatCount == 0
        if (about.value) { // the About panel takes every key but Back; Menu closes it too
            if (code == KeyEvent.KEYCODE_MENU && first) closeAbout("menu_key")
            return true
        }
        val o = open.value
        if (code == KeyEvent.KEYCODE_MENU) {
            if (first) {
                if (o != null) close("menu_key") else top()?.let { show(it) }
            }
            return o != null || top() != null
        }
        if (o == null) return false
        when {
            code == KeyEvent.KEYCODE_DPAD_UP -> if (down) selected.value = TvMenuItems.move(selected.value, o.items.size, down = false)
            code == KeyEvent.KEYCODE_DPAD_DOWN -> if (down) selected.value = TvMenuItems.move(selected.value, o.items.size, down = true)
            TvKeys.isOk(code) -> if (first) pick(o, o.items[selected.value.coerceIn(0, o.items.size - 1)])
            code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> if (first) {
                val item = o.items[selected.value.coerceIn(0, o.items.size - 1)]
                if (o.adjust(item, if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)) {
                    TapLog.tap("tv_menu.${item.id}")
                    app.ferry.ui.common.logDialog("tv_menu", item.id)
                }
            }
        }
        return true
    }

    private fun pick(r: Reg, item: TvMenuItem) {
        TapLog.tap("tv_menu.${item.id}")
        when (item) {
            TvMenuItem.WRONG -> {
                close(item.id)
                AppGraph.event("wrong", "screen" to r.screen, "note" to "")
                AppGraph.shipper.afterMarker() // A7 (CO11)
                noted.value++
            }
            TvMenuItem.ZOOM, TvMenuItem.SLIDESHOW, TvMenuItem.FRAME, TvMenuItem.CHAPTERS -> {
                close(item.id)
                r.onPick(item)
            }
            TvMenuItem.ABOUT -> {
                close(item.id)
                about.value = true
                AppGraph.event("dialog", "name" to "tv_about", "shown" to 1)
            }
            TvMenuItem.NAME -> {
                close(item.id)
                TvName.shown.value = TvName.Shown.Names
            }
            TvMenuItem.SEND -> {
                close(item.id)
                TvSend.choose()
            }
            TvMenuItem.STANDBY -> { // M243: the menu stays open showing the new value
                val on = !AppGraph.prefs.tvStandby
                app.ferry.service.TvStandbyServiceStarter.setSwitch(AppGraph.app, on)
                standbyOn.value = on
                app.ferry.ui.common.logDialog("tv_menu", if (on) "standby_on" else "standby_off")
            }
            else -> {
                app.ferry.ui.common.logDialog("tv_menu", item.id)
                r.onPick(item) // speed / shuffle / date: the menu stays open showing the new value
            }
        }
    }

    fun closeAbout(why: String) {
        if (!about.value) return
        about.value = false
        app.ferry.ui.common.logDialog("tv_about", why)
    }

    /** Drawn by `TvRoot` on top of every screen. */
    @Composable
    fun Overlay() {
        val o by open.collectAsState()
        val sel by selected.collectAsState()
        val n by noted.collectAsState()
        val aboutOn by about.collectAsState()
        val standby by standbyOn.collectAsState()
        if (aboutOn) {
            BackHandler { closeAbout("back") }
            AboutPanel()
        }
        // Composed only while open: a callback added at opening is the newest, so it comes before the screen's own
        // BackHandler even when that screen was composed after this overlay (player, viewer).
        if (o != null) BackHandler { close("back") }
        Box(Modifier.fillMaxSize()) {
            o?.let { r ->
                Column(
                    Modifier.align(Alignment.CenterEnd).padding(horizontal = 48.dp, vertical = 27.dp).widthIn(min = 320.dp)
                        .background(FerryTokens.surfaceContainerHigh, FerryTokens.shapeM).padding(12.dp).testTag("tv-menu"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    r.items.forEachIndexed { i, item ->
                        val text = r.label(item) ?: if (item == TvMenuItem.STANDBY) {
                            stringResource(R.string.tv_menu_standby, stringResource(if (standby) R.string.tv_on else R.string.tv_off))
                        } else stringResource(defaultLabel(item))
                        val on = i == sel
                        Text(
                            text,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent, FerryTokens.shapeS)
                                .border(FerryTokens.focusRing, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, FerryTokens.shapeS)
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .widthIn(min = 280.dp)
                                .testTag("tv-menu-${item.id}"),
                        )
                    }
                }
            }
            var visible by remember { mutableStateOf(false) }
            LaunchedEffect(n) {
                if (n == 0) return@LaunchedEffect
                visible = true
                notedShown = true
                delay(5_000)
                visible = false
                notedShown = false
            }
            if (visible) {
                Text(
                    stringResource(R.string.wrong_noted),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)
                        .background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(16.dp).testTag("tv-noted"),
                )
            }
        }
    }

    /** Menu › About (A2): the About line with the running version + the third-party notices; Back closes it. */
    @Composable
    private fun AboutPanel() {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val text = remember { app.ferry.ui.common.About.text(ctx) }
        // TV (B193): blank lines dropped and a small style, so the whole text fits one 1080p screen (no scrolling).
        val notices = remember { app.ferry.ui.common.About.notices(ctx).lines().filter { it.isNotBlank() }.joinToString("\n") }
        DisposableEffect(Unit) {
            aboutText = text
            onDispose { aboutText = null }
        }
        Box(Modifier.fillMaxSize().background(FerryTokens.tvBackground).testTag("tv-about")) {
            Column(
                Modifier.align(Alignment.TopStart).padding(horizontal = 64.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.about_title), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        "   " + stringResource(R.string.tv_about_back),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(R.string.about_notices), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(notices, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }

    /** Tests: the About line on show (null = the panel is closed). */
    @Volatile var aboutText: String? = null

    private fun defaultLabel(item: TvMenuItem): Int = when (item) {
        TvMenuItem.ZOOM -> R.string.tv_menu_zoom
        TvMenuItem.SPEED -> R.string.tv_menu_speed
        TvMenuItem.SHUFFLE -> R.string.tv_menu_shuffle
        TvMenuItem.DATE -> R.string.tv_menu_date
        TvMenuItem.SORT -> R.string.tv_menu_sort
        TvMenuItem.SLIDESHOW -> R.string.tv_menu_slideshow
        TvMenuItem.WRONG -> R.string.wrong_menu
        TvMenuItem.ABOUT -> R.string.tv_menu_about
        TvMenuItem.FRAME -> R.string.tv_menu_frame
        TvMenuItem.PLAY_SPEED -> R.string.tv_menu_play_speed
        TvMenuItem.LOOP_START -> R.string.tv_menu_loop_start
        TvMenuItem.LOOP_END -> R.string.tv_menu_loop_end
        TvMenuItem.LOOP_CLEAR -> R.string.tv_menu_loop_clear
        TvMenuItem.STANDBY -> R.string.tv_menu_standby
        TvMenuItem.NAME -> R.string.tv_name_title
        TvMenuItem.SEND -> R.string.tv_send_menu
        TvMenuItem.TEXT_SIZE -> R.string.tv_menu_text_size_plain
        TvMenuItem.CHAPTERS -> R.string.reader_chapters
    }
}
