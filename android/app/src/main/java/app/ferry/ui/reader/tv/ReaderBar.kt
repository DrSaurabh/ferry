package app.ferry.ui.reader.tv

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.ui.common.TapLog
import app.ferry.ui.theme.FerryTokens
import app.ferry.ui.tv.TvKeys
import kotlinx.coroutines.delay

/** The buttons of the reading bar (D§8.4). */
enum class BarButton { Smaller, Larger, Chapters, PageFit, Zoom, GoTo }

/** What a remote key does in the reader while the bar is closed (D§8.4). */
enum class ReadKey { Next, Prev, Bar }

/**
 * 2.3 Ph56 (D§8.4): the reading bar's state and keys. OK opens it with the focus on `A+` (PDF: the first button), so
 * larger text is OK, OK. No Compose focus is involved (as in the TV Menu), so the remote's keys and the phone's do the
 * same. While it is open it takes every key but Menu. Main thread.
 */
class ReaderBar(
    val buttons: List<BarButton>,
    private val press: (BarButton) -> Unit,
    /** Lines of the chapter list and the one the reader is in. */
    private val chapterCount: () -> Int = { 0 },
    private val chapterNow: () -> Int = { 0 },
    private val onChapter: (Int) -> Unit = {},
    /** "Go to" goes from 0 to this; now; what one press moves. */
    private val goMax: () -> Int,
    private val goNow: () -> Int,
    private val goStep: () -> Int = { 1 },
    private val onGoTo: (Int) -> Unit,
    private val tap: (String) -> Unit = TapLog::tap,
) {
    enum class Shown { Nothing, Buttons, Chapters, GoTo }

    var shown by mutableStateOf(Shown.Nothing)
        private set
    var selected by mutableIntStateOf(0)
        private set
    var chapter by mutableIntStateOf(0)
        private set
    var goAt by mutableIntStateOf(0)
        private set
    val open: Boolean get() = shown != Shown.Nothing
    /** Tests, reachability: what has the focus. */
    val focus: String?
        get() = when (shown) {
            Shown.Nothing -> null
            Shown.Buttons -> buttons[selected].name.lowercase()
            Shown.Chapters -> "chapter:$chapter"
            Shown.GoTo -> "goto:$goAt"
        }

    fun open(src: String) {
        if (open) return
        tap("reader.bar_$src")
        selected = buttons.indexOf(BarButton.Larger).coerceAtLeast(0)
        shown = Shown.Buttons
    }

    fun goLimit(): Int = goMax()

    fun openChapters() {
        if (chapterCount() == 0) return
        chapter = chapterNow().coerceIn(0, chapterCount() - 1)
        shown = Shown.Chapters
    }

    fun close() {
        shown = Shown.Nothing
    }

    /** Back: from the list or the slider to the buttons, then the bar closes. false = the bar is closed already. */
    fun back(): Boolean {
        shown = when (shown) {
            Shown.Nothing -> return false
            Shown.Buttons -> Shown.Nothing
            Shown.Chapters, Shown.GoTo -> Shown.Buttons
        }
        return true
    }

    /** A key while the bar is open: true = taken. */
    fun key(code: Int, down: Boolean, repeat: Int): Boolean {
        if (!open) return false
        val dir = when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> 1
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -1
            else -> 0
        }
        val ok = TvKeys.isOk(code)
        if (dir == 0 && !ok && code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN) return false
        if (!down || (ok && repeat > 0)) return true
        when (shown) {
            Shown.Buttons -> if (ok) pressed(buttons[selected]) else selected = (selected + dir).coerceIn(0, buttons.size - 1)
            Shown.Chapters -> when {
                ok -> { val i = chapter; tap("reader.chapter"); close(); onChapter(i) }
                code == KeyEvent.KEYCODE_DPAD_UP -> chapter = (chapter - 1).coerceAtLeast(0)
                code == KeyEvent.KEYCODE_DPAD_DOWN -> chapter = (chapter + 1).coerceAtMost(chapterCount() - 1)
            }
            Shown.GoTo -> when {
                ok -> { val at = goAt; tap("reader.goto_ok"); close(); onGoTo(at) }
                dir != 0 -> goAt = (goAt + dir * goStep() * heldFactor(repeat)).coerceIn(0, goMax())
            }
            Shown.Nothing -> {}
        }
        return true
    }

    private fun pressed(b: BarButton) {
        when (b) {
            BarButton.Chapters -> { tap("reader.chapters"); openChapters() }
            BarButton.GoTo -> {
                tap("reader.goto")
                goAt = goNow().coerceIn(0, goMax())
                shown = Shown.GoTo
            }
            BarButton.Zoom -> { close(); press(b) }
            else -> press(b)
        }
    }

    companion object {
        val BOOK = listOf(BarButton.Smaller, BarButton.Larger, BarButton.Chapters, BarButton.GoTo)
        val TEXT = listOf(BarButton.Smaller, BarButton.Larger, BarButton.GoTo)
        val PDF = listOf(BarButton.PageFit, BarButton.Zoom, BarButton.GoTo)

        /** "Go to" held: faster and faster. */
        fun heldFactor(repeat: Int): Int = when {
            repeat < 8 -> 1
            repeat < 24 -> 2
            else -> 4
        }

        /** The keys of reading (D§8.4); null = not the reader's. */
        fun reading(code: Int): ReadKey? = when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> ReadKey.Next
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> ReadKey.Prev
            else -> if (TvKeys.isOk(code)) ReadKey.Bar else null
        }
    }
}

/** What the bar shows of the document. */
class BarTexts(
    /** Between A− and A+: "120 %"; null = no text size. */
    val size: String?,
    /** What the page fit button does now: "Full width" or "Whole page". */
    val pageFit: String = "",
    val goTo: (Int) -> String,
    val chapterTitle: (Int) -> String = { "" },
    val chapterDepth: (Int) -> Int = { 0 },
    val chapterCount: Int = 0,
)

/** The bar at the bottom (mockup `tv-reading-bar`); [footer] = the place line, always at the same spot. */
@Composable
fun BoxScope.ReaderBarView(bar: ReaderBar, t: BarTexts, footer: @Composable () -> Unit) {
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
        if (bar.open) {
            Column(Modifier.fillMaxWidth().background(FerryTokens.surfaceContainer).testTag("reader-bar")) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
                Box(Modifier.fillMaxWidth().height(84.dp).padding(horizontal = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (bar.shown == ReaderBar.Shown.GoTo) GoToSlider(bar, t) else Buttons(bar, t)
                }
                footer()
            }
        } else footer()
    }
    if (bar.shown == ReaderBar.Shown.Chapters) ChapterList(bar, t)
}

@Composable
private fun Buttons(bar: ReaderBar, t: BarTexts) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        bar.buttons.forEachIndexed { i, b ->
            val on = bar.shown == ReaderBar.Shown.Buttons && i == bar.selected
            when (b) {
                BarButton.Smaller -> {
                    BarKey(stringResource(R.string.reader_smaller), on, "smaller")
                    Text(t.size.orEmpty(), fontSize = 26.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 6.dp).testTag("reader-size"))
                }
                BarButton.Larger -> { BarKey(stringResource(R.string.reader_larger), on, "larger"); Spacer(Modifier.weight(1f)) }
                BarButton.Chapters -> BarKey(stringResource(R.string.reader_chapters), on, "chapters")
                BarButton.PageFit -> BarKey(t.pageFit, on, "fit")
                BarButton.Zoom -> { BarKey(stringResource(R.string.reader_zoom), on, "zoom"); Spacer(Modifier.weight(1f)) }
                BarButton.GoTo -> BarKey(stringResource(R.string.reader_goto), on, "goto")
            }
        }
    }
}

@Composable
private fun BarKey(text: String, on: Boolean, tag: String) = Text(
    text, fontSize = 22.sp, fontWeight = FontWeight.Medium, maxLines = 1,
    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.scale(if (on) 1.12f else 1f)
        .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(26.dp))
        .padding(horizontal = 26.dp, vertical = 11.dp).testTag("reader-$tag"),
)

@Composable
private fun GoToSlider(bar: ReaderBar, t: BarTexts) {
    val max = remember(bar.shown) { bar.goLimit() }
    Row(Modifier.fillMaxWidth().testTag("reader-slider"), verticalAlignment = Alignment.CenterVertically) {
        Text(t.goTo(bar.goAt), fontSize = 22.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.width(210.dp))
        Box(Modifier.weight(1f).height(14.dp).background(MaterialTheme.colorScheme.surfaceVariant, FerryTokens.shapeXl)) {
            Box(Modifier.fillMaxWidth(if (max > 0) bar.goAt.toFloat() / max else 0f).fillMaxHeight().background(MaterialTheme.colorScheme.primary, FerryTokens.shapeXl))
        }
        Text(stringResource(R.string.reader_goto_hint), fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 24.dp))
    }
}

@Composable
private fun BoxScope.ChapterList(bar: ReaderBar, t: BarTexts) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (bar.chapter - 4).coerceAtLeast(0))
    LaunchedEffect(bar.chapter) {
        val seen = list.layoutInfo.visibleItemsInfo
        if (seen.isNotEmpty() && (bar.chapter <= seen.first().index || bar.chapter >= seen.last().index)) list.scrollToItem((bar.chapter - 4).coerceAtLeast(0))
    }
    Column(
        Modifier.align(Alignment.Center).fillMaxWidth(0.62f).fillMaxHeight(0.86f)
            .background(FerryTokens.surfaceContainerHigh, FerryTokens.shapeM).padding(20.dp).testTag("reader-chapters"),
    ) {
        Text(stringResource(R.string.reader_chapters), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(start = 16.dp, bottom = 12.dp))
        LazyColumn(state = list, userScrollEnabled = false, modifier = Modifier.weight(1f)) {
            items(t.chapterCount) { i ->
                val on = i == bar.chapter
                Text(
                    t.chapterTitle(i), fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent, FerryTokens.shapeS)
                        .padding(start = 16.dp + 20.dp * t.chapterDepth(i), end = 16.dp, top = 9.dp, bottom = 9.dp),
                )
            }
        }
    }
}

/** The place line: text, the bar of 2.2, percent. */
@Composable
fun PlaceLine(text: String, percent: Int) {
    Row(
        Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, bottom = 24.dp).height(28.dp).testTag("tv-book-footer"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, fontSize = 20.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurface)
        Box(Modifier.weight(1f).padding(horizontal = 20.dp).height(7.dp).background(MaterialTheme.colorScheme.surfaceVariant, FerryTokens.shapeXl)) {
            Box(Modifier.fillMaxWidth(percent / 100f).fillMaxHeight().background(MaterialTheme.colorScheme.primary, FerryTokens.shapeXl))
        }
        Text("$percent %", fontSize = 20.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** The very first time a document is open on this TV: what OK does, for 5 s (D§8.4). */
@Composable
fun BoxScope.FirstHint(bar: ReaderBar, text: String) {
    var show by remember { mutableStateOf(!AppGraph.prefs.readerHintSeen) }
    if (!show) return
    LaunchedEffect(Unit) {
        AppGraph.prefs.readerHintSeen = true
        delay(5_000)
        show = false
    }
    LaunchedEffect(bar.open) { if (bar.open) show = false }
    Text(
        text, fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp)
            .background(FerryTokens.surfaceContainerHigh, FerryTokens.shapeXl).padding(horizontal = 24.dp, vertical = 12.dp).testTag("reader-hint"),
    )
}
