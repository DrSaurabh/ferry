package app.ferry.ui.reader.tv

import android.view.KeyEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.model.BookInfo
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.PageInfo
import app.ferry.core.model.TvStateV2
import app.ferry.core.model.ZoomInfo
import app.ferry.core.reader.PageMath
import app.ferry.core.reader.TextSizes
import app.ferry.player.ResumeRule
import app.ferry.ui.common.TapLog
import app.ferry.ui.nav.Screen
import app.ferry.ui.reader.BookLoader
import app.ferry.ui.reader.BookSettingsSnapshot
import app.ferry.ui.reader.DocLoader
import app.ferry.ui.reader.PagedReader
import app.ferry.ui.reader.PagedSource
import app.ferry.ui.reader.PagedUi
import app.ferry.ui.reader.PagedWebView
import app.ferry.ui.reader.TextSession
import app.ferry.ui.theme.FerryTokens
import app.ferry.ui.tv.ControlBus
import app.ferry.ui.tv.TvKeys
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvMenuItem
import app.ferry.ui.tv.TvMenuKind
import app.ferry.ui.tv.TvStates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** Ph30 (T21, design §5.5, M218), 2.3 Ph55: an EPUB book on the TV, checked and kept by [BookLoader]. */
@Composable
fun TvBookScreen(s: Screen.TvBook, onBack: () -> Unit) {
    DisposableEffect(s) {
        TapLog.tap("book_open") // O14: every book open is answered by `book event=open result=` (G15)
        onDispose { }
    }
    TvPagedScreen(s, s.name, true, s.cast, if (s.cast) "tv_cast_book" else "tv_book", s.path?.let { ResumeRule.Item(s.name, it) }, onBack) { cache, gone ->
        BookLoader.load(cache, s, gone)
    }
}

/** 2.3 Ph55 (D§8.1): a text file on the TV, with the pages of a book. */
@Composable
fun TvTextScreen(s: Screen.TvDoc, cast: Boolean, onBack: () -> Unit) {
    DisposableEffect(s) {
        TvDocState.open(s.kind)
        AppGraph.event("doc", "event" to if (cast) "open_cast" else "open", "kind" to s.kind)
        onDispose { TvDocState.close() }
    }
    TvPagedScreen(s, s.name, false, cast, if (cast) "tv_cast_doc" else "tv_doc", if (cast) null else s.path?.let { ResumeRule.Item(s.name, it) }, onBack) { cache, gone ->
        val ui = when (val g = DocLoader.load(cache, s, cast, gone)) {
            is DocLoader.Got.Fail -> PagedUi.Message(g.text)
            is DocLoader.Got.Ok -> try {
                PagedUi.Ready(TextSession(g.key, g.file, s.name))
            } catch (e: IOException) {
                AppGraph.log("tv", "text not opened: ${app.ferry.ui.tv.TvLook.logName(s.name, s.url) ?: "a file"}: $e")
                PagedUi.Message(R.string.tv_doc_failed)
            }
        }
        if (ui is PagedUi.Ready) AppGraph.event("doc", "event" to "ready", "kind" to "text", "pages" to ui.source.parts)
        ui
    }
}

/** The text area on the TV (D§8.2): at most this wide, so a line is comfortable to read from the sofa. */
private val TEXT_WIDTH = 720.dp
private val TEXT_TOP = 64.dp
private val TEXT_BOTTOM = 72.dp

/** Between two chapters (D§8.8). */
private const val FADE_MS = 120

/**
 * 2.3 Ph55 (D§8): the reader with real pages for books and text on the TV; the moving parts are in [PagedReader]. ←/→
 * (↑/↓, ⏪/⏩) turn the page, the end of a chapter goes on to the next, the start back to the last page of the one before.
 * OK opens the reading bar ([ReaderBar]). Text size 80–200 % (the bar, Menu › Text size, or the phone's slider). The
 * place is kept on every page turn and stop.
 */
@Composable
private fun TvPagedScreen(
    of: Any, name: String, book: Boolean, cast: Boolean, owner: String, item: ResumeRule.Item?, onBack: () -> Unit,
    load: suspend (File, AtomicBoolean) -> PagedUi,
) {
    val ctx = LocalContext.current
    var ui by remember(of) { mutableStateOf<PagedUi>(PagedUi.Loading) }
    val gone = remember(of) { AtomicBoolean(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(of) {
        val got = withContext(Dispatchers.IO) {
            load(ctx.cacheDir, gone).also {
                if (it is PagedUi.Ready) OpenDoc.set(gone, it.source) // closed with the screen
                if (gone.get()) OpenDoc.closeOwned(gone) // it left while this loaded
            }
        }
        if (!gone.get()) ui = got
        TvBookState.message = (ui as? PagedUi.Message)?.let { ctx.getString(it.text) }
    }
    DisposableEffect(of) {
        TvBookState.open(name)
        onDispose {
            gone.set(true)
            OpenDoc.closeOwned(gone)
            TvBookState.close()
        }
    }
    val reader = (ui as? PagedUi.Ready)?.let { r -> remember(r) { PagedReader(r.source, item, scope, gone) } }
    val bar = reader?.let { r -> remember(r) { barOf(r) } }
    DisposableEffect(reader) {
        if (reader != null) TvBookState.watch(reader)
        TvBookState.bar = bar
        onDispose {
            reader?.stop("close")
            TvBookState.reader = null
            TvBookState.bar = null
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { reader?.save("stop") }

    TvStates.Publish(
        "book",
        TvStateV2(
            screen = if (cast) TvStateV2.SCREEN_CAST_DOC else TvStateV2.SCREEN_DOC, // a 2.1 phone sees a document; `book` says it is one
            kind = CastRequest.DOCUMENT,
            source = if (cast) TvStateV2.SOURCE_PHONE else TvStateV2.SOURCE_PC,
            title = reader?.source?.title ?: name,
            index = reader?.part ?: 0,
            count = reader?.source?.parts ?: 0,
            zoom = if (reader != null) ZoomInfo(true, reader.textZoom / 100.0, TextSizes.STEPS.first() / 100.0, TextSizes.STEPS.last() / 100.0, "text") else ZoomInfo(),
            page = reader?.takeIf { it.pages > 0 }?.let { PageInfo(it.page + 1, it.pages) }, // D§8.6: the pages of the chapter
            book = reader?.let { BookInfo(it.source.title, it.percent) },
        ),
    )
    val res = ctx.resources
    TvMenu.Items(
        owner, if (book) TvMenuKind.BOOK else TvMenuKind.TEXT,
        label = { item -> if (item == TvMenuItem.TEXT_SIZE) res.getString(R.string.tv_menu_text_size, reader?.textZoom ?: 100) else null },
        adjust = { item, dir ->
            if (item == TvMenuItem.TEXT_SIZE && reader != null) {
                reader.setZoom(if (dir > 0) TextSizes.larger(reader.textZoom) else TextSizes.smaller(reader.textZoom), "remote"); true
            } else false
        },
    ) { item ->
        if (item == TvMenuItem.TEXT_SIZE && reader != null) { // OK: one step up, after the largest the smallest
            reader.setZoom(if (reader.textZoom >= TextSizes.STEPS.last()) TextSizes.STEPS.first() else TextSizes.larger(reader.textZoom), "remote")
        }
        if (item == TvMenuItem.CHAPTERS) bar?.openChapters()
    }
    ControlBus.Accept(ControlRequest.ZOOM, ControlRequest.NEXT, ControlRequest.PREV)
    LaunchedEffect(reader) {
        val r = reader ?: return@LaunchedEffect
        ControlBus.requests.collect { c ->
            when (c.action) {
                ControlRequest.NEXT -> r.next("phone")
                ControlRequest.PREV -> r.prev("phone")
                ControlRequest.ZOOM -> {
                    val lv = c.level
                    when {
                        lv != null -> r.setZoom((lv * 100).roundToInt(), "phone")
                        c.zoom == "in" -> r.setZoom(TextSizes.larger(r.textZoom), "phone")
                        c.zoom == "out" -> r.setZoom(TextSizes.smaller(r.textZoom), "phone")
                        c.zoom == "fit" -> r.setZoom(100, "phone")
                    }
                }
                else -> {}
            }
            Unit
        }
    }
    BackHandler { if (bar?.back() != true) onBack() }
    TvKeys.Handle { e ->
        val down = e.action == KeyEvent.ACTION_DOWN
        val held = e.repeatCount > 0
        if (bar?.key(e.keyCode, down, e.repeatCount) == true) return@Handle true
        when (ReaderBar.reading(e.keyCode)) {
            ReadKey.Next -> { if (down) reader?.next("key", held); true }
            ReadKey.Prev -> { if (down) reader?.prev("key", held); true }
            ReadKey.Bar -> { if (down && !held) bar?.open("ok"); true }
            null -> false
        }
    }

    // One colour, also under the text (not the TV's gradient): the text area must not show as a box.
    Box(Modifier.fillMaxSize().background(FerryTokens.background).testTag("tv-book")) {
        when (val u = ui) {
            PagedUi.Loading -> Opening()
            is PagedUi.Message -> ReaderMessage(stringResource(u.text))
            is PagedUi.Ready -> {
                val r = reader!!
                val failed = r.failed
                if (failed != null) ReaderMessage(stringResource(failed) + if (r.parts > 1) "\n" + stringResource(if (book) R.string.reader_go_on_book else R.string.reader_go_on_text) else "") else key(r.view) { TextArea(r) }
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 48.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        r.source.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("tv-book-title"),
                    )
                }
                run { // also over the message: Previous, Next, Chapters and Go to lead on from a chapter that can't be shown (CO301)
                    val b = bar!!
                    val toc = r.source.toc
                    ReaderBarView(
                        b,
                        BarTexts(
                            size = stringResource(R.string.reader_size, r.textZoom),
                            goTo = { res.getString(R.string.reader_goto_percent, it) },
                            chapterTitle = { i -> toc.getOrNull(i)?.title ?: res.getString(R.string.reader_chapter, i + 1) },
                            chapterDepth = { i -> toc.getOrNull(i)?.depth ?: 0 },
                            chapterCount = chapterLines(r),
                        ),
                    ) {
                        val place = placeText(r)
                        LaunchedEffect(place, r.percent) { TvBookState.footer = "$place · ${r.percent} %" }
                        PlaceLine(place, r.percent)
                    }
                    if (r.ready) FirstHint(b, stringResource(if (book) R.string.reader_hint_book else R.string.reader_hint_text))
                }
            }
        }
    }
}

/** The lines of the chapter list: the book's own, else "Chapter 1…n"; a text file has none. */
internal fun chapterLines(r: PagedReader): Int = when {
    r.source.kind != PagedSource.BOOK -> 0
    r.source.toc.isEmpty() -> r.source.parts
    else -> r.source.toc.size
}

private fun barOf(r: PagedReader) = ReaderBar(
    buttons = if (r.source.kind == PagedSource.BOOK) ReaderBar.BOOK else ReaderBar.TEXT,
    press = { b ->
        val to = if (b == BarButton.Larger) TextSizes.larger(r.textZoom) else TextSizes.smaller(r.textZoom)
        TapLog.tap("reader.size_$to")
        r.setZoom(to, "remote")
    },
    chapterCount = { chapterLines(r) },
    chapterNow = { if (r.source.toc.isEmpty()) r.part else r.chapterNow },
    onChapter = { r.chapter(it, "remote") },
    goMax = { 100 },
    goNow = { r.percent },
    onGoTo = { r.goTo(it, "remote") },
)

/** The WebView, exactly the text area; Ferry draws the margins around it. Covered until its page is ready. */
@Composable
private fun BoxScope.TextArea(r: PagedReader) {
    val density = LocalDensity.current.density
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val area = remember(r) {
            with(this@BoxWithConstraints) {
                val w = minOf(TEXT_WIDTH, maxWidth - 96.dp)
                val h = maxHeight - TEXT_TOP - TEXT_BOTTOM
                PageMath.area((w.value * density).roundToInt(), (h.value * density).roundToInt(), density)
            }
        }
        // Exactly these px: a dp size would be rounded once more.
        val exact = Modifier.align(Alignment.TopCenter).padding(top = TEXT_TOP).layout { m, _ ->
            val p = m.measure(Constraints.fixed(area.width, area.height))
            layout(area.width, area.height) { p.place(0, 0) }
        }
        AndroidView(
            factory = { c ->
                try {
                    PagedWebView(c).also { r.attach(it, area) }
                } catch (e: Exception) { // the device has no WebView, or it is being updated just now
                    View(c).also { v -> v.post { r.noWebView(e) } }
                }
            },
            modifier = exact.testTag("tv-book-web"),
        )
        // Covered at once, uncovered with a short fade (none when the device's animations are off).
        val cover = remember(r) { Animatable(1f) }
        LaunchedEffect(r.ready) { if (r.ready) cover.animateTo(0f, tween(FADE_MS)) else cover.snapTo(1f) }
        if (!r.ready || cover.value > 0f) {
            Box(exact.alpha(if (r.ready) cover.value else 1f).background(FerryTokens.background).testTag("tv-book-cover")) {
                var late by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(400) // the next chapter is usually there before anyone reads this
                    late = true
                }
                if (late) Opening()
            }
        }
    }
}

@Composable
private fun BoxScope.Opening() = Text(
    stringResource(R.string.tv_doc_opening), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.align(Alignment.Center),
)

@Composable
private fun BoxScope.ReaderMessage(text: String) {
    LaunchedEffect(text) { TvBookState.message = text }
    Text(
        text, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.align(Alignment.Center).padding(48.dp).testTag("tv-book-message"),
    )
}

/** "Chapter 3 · page 5 of 24", the bar, "34 %"; while a chapter is laid out or has no pages, without the page. */
@Composable
internal fun placeText(r: PagedReader): String {
    val book = r.source.kind == PagedSource.BOOK
    val part = when {
        book -> stringResource(R.string.reader_chapter, r.part + 1)
        r.source.parts > 1 -> stringResource(R.string.reader_part, r.part + 1, r.source.parts)
        else -> null
    }
    return when {
        r.pages == 0 -> part.orEmpty()
        part == null -> stringResource(R.string.reader_page, r.page + 1, r.pages)
        else -> stringResource(R.string.reader_part_page, part, r.page + 1, r.pages)
    }
}

/** One open document (CS13 owner pattern, as `OpenPdf`): a new one or leaving the reader closes the file. */
object OpenDoc {
    private var owner: Any? = null
    private var source: PagedSource? = null

    @Synchronized
    fun set(o: Any, s: PagedSource) {
        if (source !== s) source?.let { runCatching { it.close() } }
        owner = o
        source = s
    }

    @Synchronized
    fun closeOwned(o: Any) {
        if (owner === o) {
            source?.let { runCatching { it.close() } }
            source = null
            owner = null
        }
    }
}

/** Test evidence (main thread writes): the book or text on screen. */
object TvBookState {
    @Volatile var isOpen = false
    @Volatile var name: String? = null
    @Volatile var message: String? = null
    @Volatile var footer: String? = null
    @Volatile var ready = false
    @Volatile var spine = 0
    @Volatile var chapters = 0
    @Volatile var page = 0
    @Volatile var pages = 0
    @Volatile var fraction = 0f
    @Volatile var textZoom = 100
    @Volatile var settings: BookSettingsSnapshot? = null
    @Volatile var reader: PagedReader? = null
    @Volatile var bar: ReaderBar? = null
    /** URL → status of what the WebView asked for (last 50). */
    val requests: MutableList<Pair<String, Int>> = java.util.Collections.synchronizedList(ArrayList())

    fun open(n: String) {
        isOpen = true
        name = n
        message = null
        footer = null
        ready = false
        spine = 0
        chapters = 0
        page = 0
        pages = 0
        fraction = 0f
        settings = null
        requests.clear()
    }

    fun watch(r: PagedReader) {
        reader = r
        r.onServed = { url, status ->
            if (requests.size > 50) requests.removeAt(0)
            requests += url to status
        }
        r.onChange = { update(r) }
        update(r)
    }

    private fun update(r: PagedReader) {
        spine = r.part
        chapters = r.source.parts
        page = r.page
        pages = r.pages
        fraction = r.fraction
        textZoom = r.textZoom
        settings = r.settings
        ready = r.ready
        if (r.failed == null) message = null // it goes on from another chapter
    }

    fun close() {
        isOpen = false
        ready = false
    }
}
