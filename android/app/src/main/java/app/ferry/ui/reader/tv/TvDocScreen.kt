package app.ferry.ui.reader.tv

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.PageInfo
import app.ferry.core.model.TvStateV2
import app.ferry.ui.nav.Screen
import app.ferry.ui.reader.DocLoader
import app.ferry.ui.reader.OpenPdf
import app.ferry.ui.reader.PdfPageRenderer
import app.ferry.ui.reader.PdfPages
import app.ferry.data.BookMath
import app.ferry.data.BookStore
import app.ferry.player.ResumeRule
import app.ferry.ui.common.TapLog
import app.ferry.ui.common.ZoomMath
import app.ferry.ui.reader.PdfViewportMath
import app.ferry.ui.tv.ControlBus
import app.ferry.ui.tv.TvKeys
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvMenuItem
import app.ferry.ui.tv.TvMenuKind
import app.ferry.ui.tv.TvStates
import app.ferry.ui.tv.TvZoom
import app.ferry.ui.tv.ZoomAction
import app.ferry.ui.tv.ZoomBadge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import app.ferry.ui.theme.FerryTokens

/** What the document screen shows. */
private sealed interface DocUi {
    object Loading : DocUi
    class Message(val text: Int) : DocUi
    /** [key] = the file's SHA-256: the key of its reading place. */
    class Pdf(val pages: PdfPages, val key: String) : DocUi
}

/**
 * Ph17b (design §4, M3, T8): a PDF or text file on the TV, from the PC's outbox ([cast] false) or cast from the phone
 * ([cast] true; Back ends the cast). Downloads to `cacheDir/docs/` (≤ 100 MB, else "Too large to show on the TV").
 * PDF: whole pages, or as wide as the screen (2.3 Ph56, D§8.3: → goes down the page, then on); OK opens the reading bar
 * ([ReaderBar]); zoom as in 2.2 (the [TvZoom] drives the render matrix: re-render debounced 150 ms, [PdfViewportMath]);
 * the page is kept (`BookStore`: spine = page); a broken or locked PDF says "This PDF can't be shown on the
 * TV". State v2 `screen=doc|cast_doc`, `page`. 2.3 Ph55: a text file opens in the reader with real pages
 * ([TvTextScreen]).
 */
@Composable
fun TvDocScreen(s: Screen.TvDoc, cast: Boolean = false, onBack: () -> Unit) {
    if (s.kind == Screen.TvDoc.PDF) TvPdfScreen(s, cast, onBack) else TvTextScreen(s, cast, onBack)
}

/** The page the zoom is set up for: its size in points; a new one for every page and every change of the fit. */
private class Laid(val page: Int, val w: Float, val h: Float, val scale: Float)

/** Where the reader is in the PDF: the page, "Full width" or "Whole page", and whether a page opens at its end. */
private class PdfPlace {
    var page by mutableIntStateOf(0)
    var full by mutableStateOf(false)
    var fromEnd by mutableStateOf(false)
}

/** In "Full width" Right moves down by the screen less 10 % (D§8.3). */
private const val READ_ON = 0.9f

@Composable
private fun TvPdfScreen(s: Screen.TvDoc, cast: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var ui by remember(s) { mutableStateOf<DocUi>(DocUi.Loading) }
    val gone = remember(s) { java.util.concurrent.atomic.AtomicBoolean(false) }
    val at = remember(s) { PdfPlace() }
    LaunchedEffect(s) {
        val got = withContext(Dispatchers.IO) { load(ctx.cacheDir, s, cast, gone) }
        if (got is DocUi.Pdf) AppGraph.books.get(got.key)?.let { kept ->
            at.page = kept.spine.coerceIn(0, got.pages.count - 1)
            at.full = kept.textZoom == FULL_WIDTH
        }
        ui = got
        TvDocState.message = (ui as? DocUi.Message)?.let { ctx.getString(it.text) }
    }
    DisposableEffect(s) {
        TvDocState.open(s.kind)
        AppGraph.event("doc", "event" to if (cast) "open_cast" else "open", "kind" to s.kind)
        onDispose {
            gone.set(true) // CS13: a load still running closes what it opens
            OpenPdf.closeOwned(gone)
            TvDocState.close()
        }
    }
    val pdf = ui as? DocUi.Pdf
    val pages = pdf?.pages?.count ?: 0
    val zoom = remember(s) { TvZoom(if (cast) "tv_cast_doc" else "tv_doc", onFit = { at.full = false }) }
    zoom.Shown()
    var viewW by remember { mutableIntStateOf(0) }
    var viewH by remember { mutableIntStateOf(0) }

    fun save() {
        val p = pdf ?: return
        val end = at.page == pages - 1 // the last page = finished
        AppGraph.books.save(p.key, BookStore.Pos(at.page, if (end) 1f else 0f, if (at.full) FULL_WIDTH else WHOLE_PAGE, System.currentTimeMillis(), pages),
            if (cast) null else s.path?.let { ResumeRule.Item(s.name, it) })
    }

    fun go(to: Int, how: String, end: Boolean = false) {
        if (pages == 0) return
        val next = to.coerceIn(0, pages - 1)
        if (next == at.page) return
        at.fromEnd = end
        at.page = next
        save()
        AppGraph.event("doc", "event" to "page_$how", "page" to at.page + 1, "pages" to pages)
    }

    /** A page on or back; at full width first through the page itself. */
    fun turn(dir: Int, how: String) {
        if (at.full && zoom.level == zoom.base && zoom.readOn(down = dir > 0, READ_ON)) return
        go(at.page + dir, how, end = dir < 0)
    }

    val bar = remember(pdf) {
        pdf?.let {
            ReaderBar(
                ReaderBar.PDF,
                press = { b ->
                    if (b == BarButton.Zoom) { TapLog.tap("reader.zoom"); zoom.enterMode("remote") } else {
                        at.full = !at.full
                        at.fromEnd = false
                        TapLog.tap(if (at.full) "reader.full_width" else "reader.whole_page")
                        save()
                    }
                },
                goMax = { pages - 1 }, goNow = { at.page }, goStep = { maxOf(1, pages / 100) },
                onGoTo = { to ->
                    AppGraph.event("book", "event" to "goto", "pct" to BookMath.percent(to, 0f, pages), "kind" to "pdf", "src" to "remote")
                    go(to, "goto")
                },
            )
        }
    }
    DisposableEffect(bar) {
        TvBookState.bar = bar
        onDispose { TvBookState.bar = null }
    }
    val percent = BookMath.percent(at.page, if (pages > 0 && at.page == pages - 1) 1f else 0f, pages)

    TvStates.Publish(
        "doc",
        TvStateV2(
            screen = if (cast) TvStateV2.SCREEN_CAST_DOC else TvStateV2.SCREEN_DOC,
            kind = CastRequest.DOCUMENT,
            source = if (cast) TvStateV2.SOURCE_PHONE else TvStateV2.SOURCE_PC,
            title = s.name,
            index = at.page,
            count = pages,
            zoom = zoom.info(),
            page = if (pages > 0) PageInfo(at.page + 1, pages) else null,
        ),
    )
    TvMenu.Items(if (cast) "tv_cast_doc" else "tv_doc", TvMenuKind.PDF) { item ->
        if (item == TvMenuItem.ZOOM) { bar?.close(); zoom.enterMode("remote") }
    }
    ControlBus.Accept(ControlRequest.ZOOM, ControlRequest.NEXT, ControlRequest.PREV)
    LaunchedEffect(s, pages) {
        ControlBus.requests.collect { c ->
            when (c.action) {
                ControlRequest.ZOOM -> zoom.control(c)
                ControlRequest.NEXT -> turn(1, "phone")
                ControlRequest.PREV -> turn(-1, "phone")
                else -> {}
            }
            Unit
        }
    }
    BackHandler { if (zoom.mode) zoom.leaveMode() else if (bar?.back() != true) onBack() }
    TvKeys.Handle { e ->
        val down = e.action == KeyEvent.ACTION_DOWN
        val code = e.keyCode
        val upDown = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
        when {
            zoom.key(e) -> true
            bar?.key(code, down, e.repeatCount) == true -> true
            upDown && zoom.level > 1f && zoom.level != zoom.base -> {
                // Zoomed: Up / Down move over the page (design §4).
                if (down) zoom.apply(if (code == KeyEvent.KEYCODE_DPAD_UP) ZoomAction.PAN_UP else ZoomAction.PAN_DOWN, "remote")
                true
            }
            else -> when (ReaderBar.reading(code)) {
                ReadKey.Next -> { if (down) turn(1, "key"); true }
                ReadKey.Prev -> { if (down) turn(-1, "key"); true }
                ReadKey.Bar -> { if (down && e.repeatCount == 0) bar?.open("ok"); true }
                null -> false
            }
        }
    }

    Box(
        Modifier.fillMaxSize().background(FerryTokens.pdfPage).clipToBounds().testTag("tv-doc")
            .onSizeChanged { viewW = it.width; viewH = it.height },
    ) {
        when (val u = ui) {
            DocUi.Loading -> Text(
                stringResource(R.string.tv_doc_opening), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.Center),
            )
            is DocUi.Message -> Text(
                stringResource(u.text), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.Center).testTag("tv-doc-message"),
            )
            is DocUi.Pdf -> PdfPage(u.pages, at.page, at.full, at.fromEnd, zoom, viewW, viewH) {
                ui = DocUi.Message(R.string.reader_cant_show)
                TvDocState.message = ctx.getString(R.string.reader_cant_show)
            }
        }
        ZoomBadge(zoom)
        if (bar != null) {
            val place = stringResource(R.string.reader_page, at.page + 1, pages)
            LaunchedEffect(place) { TvDocState.badge = place; TvDocState.page = at.page + 1; TvDocState.pages = pages }
            ReaderBarView(
                bar,
                BarTexts(size = null, pageFit = stringResource(if (at.full) R.string.reader_whole_page else R.string.reader_full_width),
                    goTo = { ctx.getString(R.string.reader_goto_page, it + 1) }),
            ) {
                if (bar.open) PlaceLine(place, percent) else Box(Modifier.fillMaxWidth()) {
                    Text(
                        place,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = 48.dp, vertical = 27.dp)
                            .background(FerryTokens.scrim, FerryTokens.shapeXs).padding(10.dp).testTag("tv-doc-page"),
                    )
                }
            }
            FirstHint(bar, stringResource(R.string.reader_hint_pdf))
        }
    }
}

/** What `BookStore` keeps as a PDF's "text size". */
private const val WHOLE_PAGE = 100
private const val FULL_WIDTH = 200

/** The page on show for the current fit, zoom and pan: at once for a new page, 150 ms after the last zoom or pan. */
@Composable
private fun PdfPage(p: PdfPages, page: Int, full: Boolean, fromEnd: Boolean, zoom: TvZoom, viewW: Int, viewH: Int, onCantShow: () -> Unit) {
    val said = stringResource(R.string.reader_page_broken)
    var shown by remember(p) { mutableStateOf<Bitmap?>(null) }
    var laid by remember(p) { mutableStateOf<Laid?>(null) }
    val drawn = remember(p) { arrayOfNulls<Laid>(1) }
    var bad by remember(p) { mutableIntStateOf(-1) } // the page that can't be drawn; the others can (CO304)
    val vw = viewW.toFloat()
    val vh = viewH.toFloat()
    fun broken(at: Int, e: Exception) {
        AppGraph.log("tv", "pdf page failed: $e")
        AppGraph.event("doc", "event" to "error", "kind" to "pdf", "error" to "page")
        bad = at
        TvDocState.message = said
    }
    fun fitScale(w: Float, h: Float) = if (full) PdfViewportMath.fullWidth(vw, vh, w, h) else 1f
    LaunchedEffect(p, page, full, viewW, viewH) {
        if (viewW <= 0 || viewH <= 0) return@LaunchedEffect
        val (w, h) = try {
            withContext(Dispatchers.IO) { p.size(page) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            laid = null
            zoom.setSizes(vw, vh, vw, vh) // nothing to read on in: the next key turns the page
            zoom.startAt(1f, bottom = false)
            broken(page, e)
            return@LaunchedEffect
        }
        zoom.setSizes(vw, vh, w, h)
        val scale = fitScale(w, h)
        zoom.startAt(scale, bottom = fromEnd)
        laid = Laid(page, w, h, scale)
    }
    val scale = zoom.state.scale
    val ox = zoom.state.offsetX
    val oy = zoom.state.offsetY
    LaunchedEffect(p, laid, scale, ox, oy) {
        val l = laid ?: return@LaunchedEffect
        if (drawn[0] === l && scale != l.scale) delay(150) // zooming: once it rests; reading on at full width: at once
        try {
            val b = withContext(Dispatchers.IO) { p.draw(l.page, PdfViewportMath.viewport(vw, vh, l.w, l.h, scale, ox, oy)) }
            drawn[0] = l
            shown = b
            if (bad >= 0) TvDocState.message = null
            bad = -1
            TvDocState.renders++
            TvDocState.renderedScale = scale
            AppGraph.detailed("doc", "event" to "render", "page" to l.page + 1)
            if (scale == l.scale && l.page + 1 < p.count) withContext(Dispatchers.IO) { // the next page, as it will open
                try {
                    val (w, h) = p.size(l.page + 1)
                    val s = fitScale(w, h)
                    val top = ZoomMath.maxOffset(s, vw, vh, w, h).second
                    p.prepare(l.page + 1, PdfViewportMath.viewport(vw, vh, w, h, s, 0f, top))
                } catch (e: Exception) { // it says so itself when he gets there
                    AppGraph.log("tv", "pdf page ahead failed: $e")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            AppGraph.event("doc", "event" to "error", "kind" to "pdf", "error" to "memory")
            onCantShow()
        } catch (e: Exception) {
            broken(l.page, e)
        }
    }
    if (bad == page) {
        Box(Modifier.fillMaxSize().background(FerryTokens.background), contentAlignment = Alignment.Center) {
            Text(said, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(48.dp).testTag("tv-doc-page-broken"))
        }
    } else shown?.let {
        Image(
            it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize().testTag("tv-doc-pdf"),
        )
    }
}

/** Brings [s] here ([DocLoader]) and opens it. */
private suspend fun load(cacheDir: File, s: Screen.TvDoc, cast: Boolean, gone: java.util.concurrent.atomic.AtomicBoolean): DocUi {
    OpenPdf.closeCurrent() // CS13: the previous document's renderer and its file descriptor, before its file goes
    val got = when (val g = DocLoader.load(cacheDir, s, cast, gone)) {
        is DocLoader.Got.Fail -> return DocUi.Message(g.text)
        is DocLoader.Got.Ok -> g
    }
    return try {
        val r = PdfPageRenderer(got.file)
        if (r.pageCount < 1) {
            r.close()
            DocUi.Message(R.string.tv_doc_pdf_broken)
        } else if (gone.get()) { // the screen left while this loaded: nothing to show
            r.close()
            DocUi.Message(R.string.tv_doc_failed)
        } else {
            OpenPdf.set(gone, r)
            if (gone.get()) OpenPdf.closeOwned(gone) // left between the check and the registration
            AppGraph.event("doc", "event" to "ready", "kind" to "pdf", "pages" to r.pageCount)
            DocUi.Pdf(PdfPages(r), got.key)
        }
    } catch (e: Exception) { // IOException (broken), SecurityException (password)
        AppGraph.event("doc", "event" to "error", "kind" to "pdf", "error" to e.javaClass.simpleName)
        DocUi.Message(R.string.tv_doc_pdf_broken)
    }
}

/** Test evidence (main thread writes): the document on screen. */
object TvDocState {
    @Volatile var isOpen = false
    @Volatile var kind: String? = null
    @Volatile var page = 0
    @Volatile var pages = 0
    @Volatile var badge: String? = null
    @Volatile var message: String? = null
    @Volatile var renders = 0
    @Volatile var renderedScale = 1f

    fun open(k: String) {
        isOpen = true
        kind = k
        page = 0
        pages = 0
        badge = null
        message = null
        renders = 0
        renderedScale = 1f
    }

    fun close() {
        isOpen = false
    }
}
