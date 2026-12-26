package app.ferry.ui.reader.tv

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
    class Pdf(val r: PdfPageRenderer) : DocUi
}

/**
 * Ph17b (design §4, M3, T8): a PDF or text file on the TV, from the PC's outbox ([cast] false) or cast from the phone
 * ([cast] true; Back ends the cast). Downloads to `cacheDir/docs/` (≤ 100 MB, else "Too large to show on the TV").
 * PDF: one page fitted to the screen, ←/→ (and ⏪/⏩) page, "2 / 3" badge, Menu → Zoom (the [TvZoom] drives the render
 * matrix: re-render debounced 150 ms, [PdfViewportMath]); a broken or locked PDF says "This PDF can't be shown on the
 * TV". State v2 `screen=doc|cast_doc`, `page`. 2.3 Ph55: a text file opens in the reader with real pages
 * ([TvTextScreen]).
 */
@Composable
fun TvDocScreen(s: Screen.TvDoc, cast: Boolean = false, onBack: () -> Unit) {
    if (s.kind == Screen.TvDoc.PDF) TvPdfScreen(s, cast, onBack) else TvTextScreen(s, cast, onBack)
}

@Composable
private fun TvPdfScreen(s: Screen.TvDoc, cast: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var ui by remember(s) { mutableStateOf<DocUi>(DocUi.Loading) }
    val gone = remember(s) { java.util.concurrent.atomic.AtomicBoolean(false) }
    LaunchedEffect(s) {
        ui = withContext(Dispatchers.IO) { load(ctx.cacheDir, s, cast, gone) }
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
    val zoom = remember(s) { TvZoom(if (cast) "tv_cast_doc" else "tv_doc") }
    zoom.Shown()
    var page by remember(s) { mutableIntStateOf(0) }
    val pages = (ui as? DocUi.Pdf)?.r?.pageCount ?: 0
    var viewW by remember { mutableIntStateOf(0) }
    var viewH by remember { mutableIntStateOf(0) }

    fun go(to: Int, how: String) {
        if (pages == 0) return
        val next = to.coerceIn(0, pages - 1)
        if (next == page) return
        zoom.reset()
        page = next
        AppGraph.event("doc", "event" to "page_$how", "page" to page + 1, "pages" to pages)
    }

    TvStates.Publish(
        "doc",
        TvStateV2(
            screen = if (cast) TvStateV2.SCREEN_CAST_DOC else TvStateV2.SCREEN_DOC,
            kind = CastRequest.DOCUMENT,
            source = if (cast) TvStateV2.SOURCE_PHONE else TvStateV2.SOURCE_PC,
            title = s.name,
            index = page,
            count = pages,
            zoom = zoom.info(),
            page = if (pages > 0) PageInfo(page + 1, pages) else null,
        ),
    )
    TvMenu.Items(if (cast) "tv_cast_doc" else "tv_doc", TvMenuKind.PDF) { item ->
        if (item == TvMenuItem.ZOOM) zoom.enterMode("remote")
    }
    ControlBus.Accept(ControlRequest.ZOOM, ControlRequest.NEXT, ControlRequest.PREV)
    LaunchedEffect(s, pages) {
        ControlBus.requests.collect { c ->
            when (c.action) {
                ControlRequest.ZOOM -> zoom.control(c)
                ControlRequest.NEXT -> go(page + 1, "phone")
                ControlRequest.PREV -> go(page - 1, "phone")
                else -> {}
            }
            Unit
        }
    }
    BackHandler { if (zoom.mode) zoom.leaveMode() else onBack() }
    TvKeys.Handle { e ->
        val down = e.action == KeyEvent.ACTION_DOWN
        val code = e.keyCode
        when {
            zoom.key(e) -> true
            code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (down) go(page + 1, "key"); true
            }
            code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_MEDIA_REWIND || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (down) go(page - 1, "key"); true
            }
            code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN -> {
                // Zoomed: Up / Down move over the page (design §4); fitted, the whole page is on screen already.
                if (down && zoom.level > 1f) zoom.apply(if (code == KeyEvent.KEYCODE_DPAD_UP) ZoomAction.PAN_UP else ZoomAction.PAN_DOWN, "remote")
                true
            }
            else -> false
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
            is DocUi.Pdf -> PdfPage(u.r, page, zoom, viewW, viewH)
        }
        ZoomBadge(zoom)
        if (pages > 0) {
            val badge = "${page + 1} / $pages"
            LaunchedEffect(badge) { TvDocState.badge = badge; TvDocState.page = page + 1; TvDocState.pages = pages }
            Text(
                badge,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = 48.dp, vertical = 27.dp)
                    .background(FerryTokens.scrim, FerryTokens.shapeXs).padding(10.dp).testTag("tv-doc-page"),
            )
        }
    }
}

/** The page on screen: rendered for the current zoom / pan, 150 ms after the last change (the first at once). */
@Composable
private fun PdfPage(r: PdfPageRenderer, page: Int, zoom: TvZoom, viewW: Int, viewH: Int) {
    var shown by remember(r) { mutableStateOf<Bitmap?>(null) }
    var first by remember(r) { mutableStateOf(true) }
    val scale = zoom.state.scale
    val ox = zoom.state.offsetX
    val oy = zoom.state.offsetY
    LaunchedEffect(r, page, viewW, viewH) {
        if (viewW <= 0 || viewH <= 0) return@LaunchedEffect
        val (pw, ph) = withContext(Dispatchers.IO) { r.pageSize(page) }
        zoom.setSizes(viewW.toFloat(), viewH.toFloat(), pw, ph)
    }
    LaunchedEffect(r, page, scale, ox, oy, viewW, viewH) {
        if (viewW <= 0 || viewH <= 0) return@LaunchedEffect
        if (!first) delay(150)
        first = false
        try {
            val b = withContext(Dispatchers.IO) {
                val (pw, ph) = r.pageSize(page)
                r.render(page, PdfViewportMath.viewport(viewW.toFloat(), viewH.toFloat(), pw, ph, scale, ox, oy))
            }
            shown = b
            TvDocState.renders++
            TvDocState.renderedScale = scale
            AppGraph.detailed("doc", "event" to "render", "page" to page + 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppGraph.log("tv", "pdf render failed: $e")
        }
    }
    shown?.let {
        Image(
            it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize().testTag("tv-doc-pdf"),
        )
    }
}

/** Brings [s] here ([DocLoader]) and opens it. */
private suspend fun load(cacheDir: File, s: Screen.TvDoc, cast: Boolean, gone: java.util.concurrent.atomic.AtomicBoolean): DocUi {
    OpenPdf.closeCurrent() // CS13: the previous document's renderer and its file descriptor, before its file goes
    val f = when (val g = DocLoader.load(cacheDir, s, cast, gone)) {
        is DocLoader.Got.Fail -> return DocUi.Message(g.text)
        is DocLoader.Got.Ok -> g.file
    }
    return try {
        val r = PdfPageRenderer(f)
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
            DocUi.Pdf(r)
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
