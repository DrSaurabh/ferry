package app.ferry.ui.reader.tv

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.PageInfo
import app.ferry.core.model.TvStateV2
import app.ferry.ui.nav.Screen
import app.ferry.ui.reader.OpenPdf
import app.ferry.ui.reader.PdfPageRenderer
import app.ferry.ui.reader.PdfViewportMath
import app.ferry.ui.reader.TextDoc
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import app.ferry.core.cast.CastFile
import app.ferry.core.download.HashingStream
import app.ferry.core.download.Verdict
import app.ferry.ui.reader.BookLoader
import java.io.File
import java.io.IOException
import app.ferry.ui.theme.FerryTokens

/** What the document screen shows. */
private sealed interface DocUi {
    object Loading : DocUi
    class Message(val text: Int) : DocUi
    class Pdf(val r: PdfPageRenderer) : DocUi
    class Txt(val t: TextDoc.Text) : DocUi
}

/**
 * Ph17b (design §4, M3, T8): a PDF or text file on the TV, from the PC's outbox ([cast] false) or cast from the phone
 * ([cast] true; Back ends the cast). Downloads to `cacheDir/docs/` (≤ 100 MB, else "Too large to show on the TV").
 * PDF: one page fitted to the screen, ←/→ (and ⏪/⏩) page, "2 / 3" badge, Menu → Zoom (the [TvZoom] drives the render
 * matrix: re-render debounced 150 ms, [PdfViewportMath]); a broken or locked PDF says "This PDF can't be shown on the
 * TV". Text: first 1 MB, 28 sp, ↑/↓ scroll by a screen. State v2 `screen=doc|cast_doc`, `page`.
 */
@Composable
fun TvDocScreen(s: Screen.TvDoc, cast: Boolean = false, onBack: () -> Unit) {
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
    val pdf = s.kind == Screen.TvDoc.PDF
    val zoom = remember(s) { TvZoom(if (cast) "tv_cast_doc" else "tv_doc") }
    if (pdf) zoom.Shown()
    var page by remember(s) { mutableIntStateOf(0) }
    val pages = (ui as? DocUi.Pdf)?.r?.pageCount ?: 0
    var viewW by remember { mutableIntStateOf(0) }
    var viewH by remember { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()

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
            zoom = if (pdf) zoom.info() else app.ferry.core.model.ZoomInfo(),
            page = if (pages > 0) PageInfo(page + 1, pages) else null,
        ),
    )
    TvMenu.Items(if (cast) "tv_cast_doc" else "tv_doc", if (pdf) TvMenuKind.PDF else TvMenuKind.TEXT) { item ->
        if (item == TvMenuItem.ZOOM && pdf) zoom.enterMode("remote")
    }
    if (pdf) ControlBus.Accept(ControlRequest.ZOOM, ControlRequest.NEXT, ControlRequest.PREV) else ControlBus.Accept(ControlRequest.NEXT, ControlRequest.PREV)
    LaunchedEffect(s, pages) {
        ControlBus.requests.collect { c ->
            when (c.action) {
                ControlRequest.ZOOM -> if (pdf) zoom.control(c)
                ControlRequest.NEXT -> if (pdf) go(page + 1, "phone") else scope.launch { list.animateScrollBy(viewH * 0.9f) }
                ControlRequest.PREV -> if (pdf) go(page - 1, "phone") else scope.launch { list.animateScrollBy(-viewH * 0.9f) }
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
            pdf && zoom.key(e) -> true
            pdf && (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_NEXT) -> {
                if (down) go(page + 1, "key"); true
            }
            pdf && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_MEDIA_REWIND || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) -> {
                if (down) go(page - 1, "key"); true
            }
            pdf && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) -> {
                // Zoomed: Up / Down move over the page (design §4); fitted, the whole page is on screen already.
                if (down && zoom.level > 1f) zoom.apply(if (code == KeyEvent.KEYCODE_DPAD_UP) ZoomAction.PAN_UP else ZoomAction.PAN_DOWN, "remote")
                true
            }
            !pdf && (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_REWIND) -> {
                if (down) {
                    val by = viewH * 0.9f * if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_MEDIA_REWIND) -1 else 1
                    scope.launch { list.animateScrollBy(by) }
                }
                true
            }
            else -> false
        }
    }

    Box(
        Modifier.fillMaxSize().background(if (pdf) FerryTokens.pdfPage else Color.Black).clipToBounds().testTag("tv-doc")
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
            is DocUi.Txt -> {
                LaunchedEffect(u) { TvDocState.lines = u.t.lines.size }
                LaunchedEffect(list.firstVisibleItemIndex) { TvDocState.firstLine = list.firstVisibleItemIndex }
                LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 64.dp).testTag("tv-doc-text")) {
                    itemsIndexed(u.t.lines) { _, line ->
                        Text(line, color = MaterialTheme.colorScheme.onSurface, fontSize = 28.sp, lineHeight = 36.sp, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        if (pdf) ZoomBadge(zoom)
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

private const val MAX_BYTES = 100L * 1024 * 1024

/** Downloads [s] into `cacheDir/docs/` (only this file is kept) and opens it. */
private suspend fun load(cacheDir: File, s: Screen.TvDoc, cast: Boolean, gone: java.util.concurrent.atomic.AtomicBoolean): DocUi {
    OpenPdf.closeCurrent() // CS13: the previous document's renderer and its file descriptor, before its file goes
    val dir = File(cacheDir, "docs").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    val f = File(dir, if (s.kind == Screen.TvDoc.PDF) "doc.pdf" else "doc.txt")
    // Ph32 (M2): a PDF a phone copied to this TV (From phones row) — the TV's own checked copy, opened from
    // `files/received/` only (no other file: URL is taken).
    if (s.url.startsWith("file:")) {
        val src = try { File(java.net.URI(s.url)) } catch (e: Exception) { null }
        val received = app.ferry.core.cast.ReceivedFiles.dir(AppGraph.app.filesDir).canonicalFile
        if (src == null || src.canonicalFile.parentFile != received || !src.isFile) {
            AppGraph.log("tv", "document refused: ${s.name} is not a received file")
            return DocUi.Message(R.string.tv_doc_failed)
        }
        if (src.length() > MAX_BYTES) return DocUi.Message(R.string.tv_doc_too_large)
        try {
            src.copyTo(f, overwrite = true)
        } catch (e: IOException) {
            AppGraph.log("tv", "document copy failed: ${s.name}: $e")
            return DocUi.Message(R.string.tv_doc_failed)
        }
    } else try {
        for (attempt in 1..2) { // B7 (CS211, S2): checked like a book; other bytes = once more, then said
            val (hex, phoneHash) = fetch(s, f) ?: return DocUi.Message(R.string.tv_doc_too_large)
            if (verdict(s, cast, f.length(), hex, phoneHash, attempt)) break
            f.delete()
            if (attempt == 2) return DocUi.Message(R.string.tv_doc_not_intact)
        }
    } catch (e: IOException) {
        AppGraph.log("tv", "document download failed: ${s.name}: $e")
        return DocUi.Message(R.string.tv_doc_failed)
    } catch (e: IllegalArgumentException) {
        AppGraph.log("tv", "document URL refused: ${s.name}: $e")
        return DocUi.Message(R.string.tv_doc_failed)
    }
    return if (s.kind == Screen.TvDoc.PDF) {
        try {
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
    } else {
        val t = TextDoc.read(f)
        AppGraph.event("doc", "event" to "ready", "kind" to "text", "pages" to t.lines.size)
        DocUi.Txt(t)
    }
}

/** Downloads [s] to [f]: its SHA-256 and the phone's own hash of it (a 2.2 phone's cast), or null = too large. */
private fun fetch(s: Screen.TvDoc, f: File): Pair<String, String?>? {
    AppGraph.httpClient().newCall(Request.Builder().url(s.url).build()).execute().use { resp ->
        if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
        val body = resp.body ?: throw IOException("no body")
        var total = 0L
        val out = HashingStream(f.outputStream())
        var tooLarge = body.contentLength() > MAX_BYTES
        out.use {
            body.byteStream().use { inp ->
                val buf = ByteArray(64 * 1024)
                while (!tooLarge) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) tooLarge = true else out.write(buf, 0, n)
                }
            }
        }
        if (tooLarge) {
            f.delete()
            AppGraph.event("doc", "event" to "error", "kind" to s.kind, "error" to "too_large")
            return null
        }
        return out.hex() to resp.header(CastFile.HASH_HEADER)?.trim()?.lowercase()?.takeIf { it.length == 64 }
    }
}

private fun fromConnectedPc(url: String): Boolean = AppGraph.connection.api()?.base?.isHostOf(url) == true

/**
 * true = show it. Unlike a book (kept in the cache) a document is only looked at, so "couldn't check" (a 2.1 phone or
 * PC, the PC busy) still shows it, logged `unverified`; only other bytes than the original are refused.
 */
private suspend fun verdict(s: Screen.TvDoc, cast: Boolean, size: Long, hex: String, phoneHash: String?, attempt: Int): Boolean {
    val v = when {
        cast -> if (phoneHash == null) Verdict.Unverified else if (phoneHash == hex) Verdict.Ok else Verdict.Mismatch
        // R205: only the PC that sent it can say (a phone may show a file of another PC than this TV is connected to).
        !fromConnectedPc(s.url) -> Verdict.Unverified
        else -> BookLoader.askPc(hex, s.name, size, null, s.kind, s.url, BookLoader.fsLocOf(s.url), BookLoader.outboxIdOf(s.url), limitMs = 10_000)
    }
    val result = when (v) {
        Verdict.Ok -> if (attempt > 1) "retry_ok" else "ok"
        Verdict.Mismatch -> "mismatch"
        Verdict.Changed -> "mismatch" // replaced on the PC meanwhile: the second download gets the new one
        Verdict.Timeout, Verdict.Unverified -> "unverified"
    }
    AppGraph.event("verify", "dir" to "down", "result" to result, "size" to size, "name" to s.name)
    return result != "mismatch"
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
    @Volatile var lines = 0
    @Volatile var firstLine = 0

    fun open(k: String) {
        isOpen = true
        kind = k
        page = 0
        pages = 0
        badge = null
        message = null
        renders = 0
        renderedScale = 1f
        lines = 0
        firstLine = 0
    }

    fun close() {
        isOpen = false
    }
}
