package app.ferry.ui.reader.phone

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.cast.TvOpen
import app.ferry.core.files.FileTypes
import app.ferry.core.fs.FsEntry
import app.ferry.core.reader.TextSizes
import app.ferry.core.reader.WebPage
import app.ferry.service.Downloads
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryIconButton
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.Format
import app.ferry.ui.common.LogError
import app.ferry.ui.common.TapLog
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.phone.pc.LookViewModel
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.looked
import app.ferry.ui.phone.preview.WebDoc
import app.ferry.ui.phone.preview.WebPreview
import app.ferry.ui.reader.BookLoader
import app.ferry.core.reader.DocRef
import app.ferry.ui.reader.PagedReader
import app.ferry.ui.reader.PagedSource
import app.ferry.ui.reader.PagedUi
import app.ferry.ui.reader.PdfPageRenderer
import app.ferry.ui.reader.PdfPages
import app.ferry.ui.reader.TextSession
import app.ferry.ui.reader.tv.chapterLines
import app.ferry.ui.reader.tv.placeText
import app.ferry.ui.theme.FerryTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** What lies over the page. */
enum class ReaderPanel { None, Bar, GoTo, Chapters }

/** Design §8.7: so long after the last touch the screen stays on. */
object ReaderTime {
    const val DEFAULT_MS = 10 * 60_000L
    @Volatile var keepOnMs = DEFAULT_MS // tests: shorter
}

/** Test evidence: the document on the phone's screen. */
object PhoneReaderProbe {
    @Volatile var name: String? = null
    @Volatile var ready = false
    @Volatile var message: Int? = null
    @Volatile var place = ""
    @Volatile var panel = ReaderPanel.None
    @Volatile var keepsScreenOn = false
    @Volatile var reader: PagedReader? = null
    @Volatile var pdf: PdfState? = null
}

/** The document that is open, or why it isn't. */
private sealed interface Doc {
    class Copying(val got: Long) : Doc
    class Message(val text: Int) : Doc
    class Pages(val source: PagedSource) : Doc
    class Pdf(val pages: PdfPages, val file: PdfPageRenderer, val key: String) : Doc
    class Web(val page: WebDoc) : Doc
    fun close() = when (this) {
        is Pages -> source.close()
        is Pdf -> file.close()
        else -> Unit
    }
}

/**
 * 2.3 Ph57 (design §8.7, §9; mockup `phone-reader`): books, PDF and text on the phone, read-only: the file is copied into
 * Ferry's cache and checked ([PhoneDocLoader]), then shown from there; the other device may go away. Tap on the right third =
 * next page, left = previous, middle = title and bar; a swipe turns the page with the finger. Back closes the list or the
 * slider, then the reader. While the bar is there it covers some lines, so a tap beside it only closes it.
 */
@Composable
fun PhoneReaderScreen(nav: Navigator, doc: DocRef, onTv: (TvOpen.Plan) -> Unit) {
    val ctx = LocalContext.current
    val conn by AppGraph.connection.state.collectAsState()
    val look: LookViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val now = looked(look, conn, if (doc.pc) null else doc.device)
    val device = doc.device
    val loc = doc.loc
    // rule 0: only the document's own device; another PC in the meantime is not it
    val api = now.api.takeIf { device != null && now.key?.let { k -> device.fits(k.id, k.name) } == true }
    val whose = device?.name.orEmpty().ifBlank { stringResource(R.string.your_pc) }
    var got by remember { mutableLongStateOf(0L) }
    var ui by remember { mutableStateOf<Doc>(Doc.Copying(0)) }
    var turn by remember { mutableIntStateOf(0) } // "Try again"
    var panel by remember { mutableStateOf(ReaderPanel.None) }
    val scope = rememberCoroutineScope()
    val gone = remember { AtomicBoolean(false) }
    val opening = remember { AtomicReference<Doc?>(null) } // opened, but not on the screen yet
    BackHandler(enabled = nav.stack.size > 1) { if (panel == ReaderPanel.GoTo || panel == ReaderPanel.Chapters) panel = ReaderPanel.Bar else nav.pop() }

    val kind = if (doc.open == FileTypes.Open.Web) "web" else doc.kind
    fun failed(text: Int, reason: String) {
        AppGraph.event("preview", "event" to "failed", "kind" to kind, "reason" to reason)
        ui = Doc.Message(text)
    }
    LaunchedEffect(turn) {
        ui = Doc.Copying(0)
        got = 0
        AppGraph.event("preview", "event" to "open", "kind" to kind)
        val loaded = withContext(Dispatchers.IO) { PhoneDocLoader.load(ctx, AppGraph.docs, api, doc) { got = it } }
        when (loaded) {
            is PhoneDocLoader.Got.Fail -> failed(loaded.text, loaded.reason)
            is PhoneDocLoader.Got.Ok -> {
                val opened = withContext(Dispatchers.IO) {
                    open(loaded, gone).also {
                        opening.set(it.first)
                        if (gone.get()) opening.getAndSet(null)?.close()
                    }
                }
                val d = opened.first
                opening.set(null)
                if (d == null) {
                    withContext(Dispatchers.IO) { AppGraph.docs.drop(loaded.doc) }
                    failed(opened.second, "cant_show")
                } else ui = d
            }
        }
    }
    DisposableEffect(Unit) {
        PhoneReaderProbe.name = doc.name
        onDispose {
            AppGraph.event("preview", "event" to "close", "kind" to kind)
            PhoneReaderProbe.name = null
            PhoneReaderProbe.ready = false
            PhoneReaderProbe.message = null
            PhoneReaderProbe.place = ""
            PhoneReaderProbe.keepsScreenOn = false
        }
    }

    // The screen stays on for ten minutes after the last touch (not longer: he may have put it down).
    val view = LocalView.current
    var touched by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(touched / 1000) {
        view.keepScreenOn = true
        PhoneReaderProbe.keepsScreenOn = true
        delay(ReaderTime.keepOnMs)
        view.keepScreenOn = false
        PhoneReaderProbe.keepsScreenOn = false
    }
    DisposableEffect(view) { onDispose { view.keepScreenOn = false } }

    val d = ui
    val reader = (d as? Doc.Pages)?.let { p -> remember(p) { PagedReader(p.source, null, scope, gone, PHONE_SIZE) } }
    val pdf = (d as? Doc.Pdf)?.let { p -> remember(p) { PdfState(p.pages, p.key) } }
    val web = (d as? Doc.Web)?.page
    DisposableEffect(d) {
        PhoneReaderProbe.reader = reader
        PhoneReaderProbe.pdf = pdf
        onDispose {
            reader?.stop("close")
            pdf?.stop()
            d.close()
            PhoneReaderProbe.reader = null
            PhoneReaderProbe.pdf = null
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            gone.set(true)
            opening.getAndSet(null)?.close()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { reader?.save("stop") }

    val message = (d as? Doc.Message)?.text ?: reader?.failed?.let(::phoneWords) ?: pdf?.failed ?: web?.failed
    val place = when {
        reader != null -> placeText(reader)
        pdf != null -> stringResource(R.string.reader_page, pdf.page + 1, pdf.count)
        else -> ""
    }
    val percent = reader?.percent ?: pdf?.percent ?: 0
    val shows = message == null && (reader != null || pdf != null)
    val stuck = message != null && ((reader?.parts ?: 0) > 1 || (pdf?.count ?: 0) > 1) // one part or page: the others can still be read (CO301, CO304)
    val ready = message == null && (reader?.ready ?: pdf?.shown ?: web?.shown ?: false) // read here: a SideEffect alone isn't run again when it changes
    SideEffect {
        PhoneReaderProbe.message = message
        PhoneReaderProbe.place = place
        PhoneReaderProbe.panel = panel
        PhoneReaderProbe.ready = ready
    }

    fun turnPage(dir: Int, how: String) {
        panel = ReaderPanel.None
        if (dir > 0) reader?.next(how) else reader?.prev(how)
        pdf?.turn(dir)
    }
    val tap = { at: Float -> // where on the page, 0 left to 1 right
        when {
            panel != ReaderPanel.None -> panel = ReaderPanel.None
            at < 1 / 3f -> turnPage(-1, "tap")
            at > 2 / 3f -> turnPage(1, "tap")
            else -> { TapLog.tap("reader.bar"); panel = ReaderPanel.Bar }
        }
    }
    val next = stringResource(R.string.reader_next)
    val prev = stringResource(R.string.reader_prev)
    val more = stringResource(R.string.reader_show_bar)
    // TalkBack: the page is one thing that says where one is, with "Next page" and "Previous page" as its actions.
    val spoken = Modifier.semantics {
        contentDescription = place
        onClick(more) { panel = if (panel == ReaderPanel.None) ReaderPanel.Bar else ReaderPanel.None; true }
        customActions = listOf(CustomAccessibilityAction(next) { turnPage(1, "talkback"); true }, CustomAccessibilityAction(prev) { turnPage(-1, "talkback"); true })
    }
    val topBar = @Composable { m: Modifier ->
        ReaderTopBar(
            title = reader?.source?.title ?: doc.name,
            onBack = { nav.pop() },
            // the TV checks a document against its PC (B585)
            onTv = if (doc.pc && doc.open != FileTypes.Open.Web && api != null && message == null && loc != null) ({
                val e = FsEntry(doc.name, doc.kind, doc.size, doc.mtimeMs)
                TvOpen.one(e, listOf(e), 0) { api.absoluteUrl(api.fsFileUrl(loc)) }?.let(onTv)
                Unit
            }) else null,
            onSave = if (api != null && device != null && loc != null) ({
                PcExplorer.save(ctx, api, device, listOf(loc to FsEntry(doc.name, doc.kind, doc.size, doc.mtimeMs)), !doc.pc)
            }) else null,
            status = saveText(doc),
            modifier = m,
        )
    }
    Box(
        Modifier.fillMaxSize().background(FerryTokens.background).testTag("phone-reader").pointerInput(Unit) {
            awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); touched = SystemClock.uptimeMillis() } }
        },
    ) {
        if (web != null && message == null) Column(Modifier.fillMaxSize()) { // nothing lies over it: it scrolls and has no pages
            topBar(Modifier)
            WebPreview(web, Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)))
        } else if (shows) Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (reader != null) PhonePages(reader, spoken, tap, onSwipe = { panel = ReaderPanel.None })
                if (pdf != null) PhonePdf(pdf, spoken, tap)
            }
            PlaceRow(place, percent, Modifier.testTag("reader-place"))
        } else Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 24.dp).padding(top = 88.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            if (message == null) {
                val part = if (doc.size > 0) (got * 100 / doc.size).toInt().coerceIn(0, 100) else 0
                Text(if (part >= 100) stringResource(R.string.doc_checking, doc.name) else stringResource(R.string.doc_opening, doc.name, part),
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.testTag("reader-opening"))
                LinearProgressIndicator(progress = { part / 100f }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.doc_opening_back), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val words = stringResource(message, whose, Format.size(PhoneDocLoader.max(doc.open)))
                LogError(words)
                Text(words, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.testTag("reader-message"))
                if (stuck) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FerryTonalButton(onClick = onClickLogged("reader.prev") { turnPage(-1, "button") }, Modifier.testTag("reader-stuck-prev")) { Text(prev) }
                    FerryTonalButton(onClick = onClickLogged("reader.next") { turnPage(1, "button") }, Modifier.testTag("reader-stuck-next")) { Text(next) }
                }
                if (message in AGAIN) FerryButton(onClick = onClickLogged("reader.again") { turn++ }) { Text(stringResource(R.string.try_again)) }
            }
        }

        val bar = panel != ReaderPanel.None
        if ((web == null || message != null) && (bar || !shows)) topBar(Modifier.align(Alignment.TopCenter))
        if (bar && shows || stuck) BottomBar(
            panel, { panel = it }, place, percent,
            size = reader?.textZoom?.takeIf { !stuck },
            onSize = { z -> TapLog.tap("reader.size_$z"); reader?.setZoom(z, "touch") },
            chapters = reader?.let(::chapterLines) ?: 0,
            full = pdf?.takeIf { it.canFill && !stuck }?.full,
            onFull = { pdf?.let { it.full = !it.full; TapLog.tap(if (it.full) "reader.full_width" else "reader.whole_page"); it.save() } },
            onZoom = pdf?.takeIf { !stuck }?.let { p -> { TapLog.tap("reader.zoom"); p.zoomAsk++ } },
            goMax = pdf?.let { it.count - 1 } ?: 100,
            goNow = pdf?.page ?: percent,
            goText = { v -> if (pdf != null) ctx.getString(R.string.reader_goto_page, v + 1) else ctx.getString(R.string.reader_goto_percent, v) },
            onGoTo = { v -> TapLog.tap("reader.goto_ok"); if (pdf != null) pdf.goTo(v, "touch") else reader?.goTo(v, "touch") },
        )
        if (panel == ReaderPanel.Chapters && reader != null) Chapters(reader) { panel = ReaderPanel.None }
        if (shows && ready) FirstHint(panel != ReaderPanel.None)
    }
}

/** The line of a "Save to phone" of this document, once there is one. */
@Composable
internal fun saveText(doc: DocRef): String? {
    val all by AppGraph.downloads.state.collectAsState()
    val id = Downloads.fsId(doc.device ?: return null, doc.loc ?: return null)
    val st = all[id]
    val f = AppGraph.downloads.file(id) ?: return null
    return PcExplorer.statusText(LocalContext.current.resources, st, f)
}

/** 100 % = 16.5 CSS px on the phone (the TV: 22). */
private const val PHONE_SIZE = 0.75f

/** After these another try may help. */
private val AGAIN = setOf(R.string.doc_no_device, R.string.doc_not_checked, R.string.doc_not_intact, R.string.doc_failed, R.string.doc_no_room)

/** The reader's own messages speak of the TV; here they are the phone's. */
private fun phoneWords(text: Int): Int = when (text) {
    R.string.tv_book_locked -> R.string.tv_book_locked
    R.string.tv_book_too_big, R.string.tv_book_page_too_big -> R.string.doc_too_big_inside
    R.string.reader_cant_show, R.string.reader_part_broken -> text
    else -> R.string.doc_broken
}

/** Opens the checked copy: the document, or null and why not. */
private fun open(got: PhoneDocLoader.Got.Ok, gone: AtomicBoolean): Pair<Doc?, Int> {
    val key = got.doc.key!!
    return try {
        when (got.doc.open) {
            FileTypes.Open.Pdf -> {
                val r = PdfPageRenderer(got.file)
                if (r.pageCount > 0) Doc.Pdf(PdfPages(r), r, key) to 0 else { r.close(); null to R.string.doc_broken }
            }
            FileTypes.Open.Web -> if (got.file.length() <= WebPage.MAX_BYTES) Doc.Web(WebDoc(WebPage.ready(got.file.readBytes()))) to 0
                else Doc.Pages(TextSession(key, got.file, got.doc.name)) to 0
            FileTypes.Open.Book -> when (val b = BookLoader.open(got.file, key, got.doc.name, gone)) {
                is PagedUi.Ready -> Doc.Pages(b.source) to 0
                is PagedUi.Message -> null to phoneWords(b.text)
                PagedUi.Loading -> null to R.string.doc_broken
            }
            else -> Doc.Pages(TextSession(key, got.file, got.doc.name)) to 0
        }
    } catch (e: Exception) { // IOException (damaged), SecurityException (password)
        AppGraph.log("reader", "not opened: ${e.javaClass.simpleName}")
        null to R.string.doc_broken
    } catch (e: OutOfMemoryError) { // a web page is held as a whole
        AppGraph.log("reader", "not opened: memory")
        null to R.string.doc_too_big_inside
    }
}

@Composable
internal fun ReaderTopBar(title: String, onBack: () -> Unit, onTv: (() -> Unit)?, onSave: (() -> Unit)?, status: String?, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
            .pointerInput(Unit) { detectTapGestures { } } // a tap beside a button is none on the page
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).testTag("reader-top"),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FerryIconButton(onClickLogged("reader.back", onBack), R.drawable.ic_arrow_back, stringResource(R.string.back), Modifier.testTag("reader-back"))
            Text(title, Modifier.weight(1f).testTag("reader-title"), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface)
            if (onTv != null) FerryIconButton(onClickLogged("reader.tv", onTv), R.drawable.ic_cast, stringResource(R.string.show_on_tv), Modifier.testTag("reader-tv"))
            if (onSave != null) FerryIconButton(onClickLogged("reader.save", onSave), R.drawable.ic_download, stringResource(R.string.pc_save), Modifier.testTag("reader-save"))
        }
        if (status != null) Text(status, Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp).testTag("reader-saved"), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary)
    }
}

/** "Chapter 3 · page 5 of 24" and "34 %": always there, small, under the page. */
@Composable
private fun PlaceRow(place: String, percent: Int, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(place, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Text(stringResource(R.string.reader_size, percent), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The TV's bar for fingers: A− 120 % A+ · Chapters · Go to; a PDF: Full width · Zoom · Go to. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.BottomBar(
    panel: ReaderPanel, onPanel: (ReaderPanel) -> Unit, place: String, percent: Int,
    size: Int?, onSize: (Int) -> Unit, chapters: Int, full: Boolean?, onFull: () -> Unit, onZoom: (() -> Unit)?,
    goMax: Int, goNow: Int, goText: (Int) -> String, onGoTo: (Int) -> Unit,
) {
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(MaterialTheme.colorScheme.surface)
            .pointerInput(Unit) { detectTapGestures { } }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(top = 12.dp).testTag("reader-bar"),
    ) {
        if (panel == ReaderPanel.GoTo) {
            var at by remember { mutableFloatStateOf(goNow.toFloat()) }
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("reader-slider")) {
                Text(goText(at.roundToInt()), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Slider(at, { at = it }, valueRange = 0f..goMax.coerceAtLeast(1).toFloat(), onValueChangeFinished = { onGoTo(at.roundToInt()) }, modifier = Modifier.testTag("reader-goto-slider"),
                    colors = SliderDefaults.colors(inactiveTrackColor = FerryTokens.surfaceContainerHigh, inactiveTickColor = FerryTokens.surfaceContainerHigh)) // violet is the TV's

            }
        } else FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (size != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BarKey(stringResource(R.string.reader_smaller), "smaller", stringResource(R.string.ctl_text_smaller), enabled = size > TextSizes.STEPS.first()) { onSize(TextSizes.smaller(size)) }
                Text(stringResource(R.string.reader_size, size), Modifier.testTag("reader-size"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                BarKey(stringResource(R.string.reader_larger), "larger", stringResource(R.string.ctl_text_larger), enabled = size < TextSizes.STEPS.last()) { onSize(TextSizes.larger(size)) }
            }
            if (chapters > 0) BarKey(stringResource(R.string.reader_chapters), "chapters") { TapLog.tap("reader.chapters"); onPanel(ReaderPanel.Chapters) }
            if (full != null) BarKey(stringResource(if (full) R.string.reader_whole_page else R.string.reader_full_width), "fit") { onFull() }
            if (onZoom != null) BarKey(stringResource(R.string.reader_zoom), "zoom") { onZoom() }
            BarKey(stringResource(R.string.reader_goto), "goto", enabled = goMax > 0) { TapLog.tap("reader.goto"); onPanel(ReaderPanel.GoTo) }
        }
        PlaceRow(place, percent)
    }
}

@Composable
private fun BarKey(text: String, tag: String, says: String? = null, enabled: Boolean = true, onClick: () -> Unit) = FerryTonalButton(
    onClick, // tap-id: caller
    Modifier.testTag("reader-$tag").then(if (says != null) Modifier.semantics { contentDescription = says } else Modifier), enabled,
) { Text(text, style = MaterialTheme.typography.titleSmall, maxLines = 1) }

/** The chapters of the book; a tap goes there. Back or a tap beside the list closes it. */
@Composable
private fun BoxScope.Chapters(r: PagedReader, onDone: () -> Unit) {
    val toc = r.source.toc
    val now = if (toc.isEmpty()) r.part else r.chapterNow
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (now - 3).coerceAtLeast(0))
    Box(Modifier.fillMaxSize().background(FerryTokens.scrim).pointerInput(Unit) { detectTapGestures { onDone() } })
    Column(
        Modifier.align(Alignment.Center).windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp).fillMaxWidth().fillMaxHeight(0.8f)
            .background(FerryTokens.surfaceContainerHigh, FerryTokens.shapeL).pointerInput(Unit) { detectTapGestures { } }.padding(vertical = 16.dp).testTag("reader-chapters-list"),
    ) {
        Text(stringResource(R.string.reader_chapters), Modifier.padding(start = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        LazyColumn(Modifier.weight(1f), state = list) {
            items(chapterLines(r)) { i ->
                val e = toc.getOrNull(i)
                Row(
                    Modifier.fillMaxWidth().background(if (i == now) MaterialTheme.colorScheme.primaryContainer else FerryTokens.surfaceContainerHigh)
                        .clickable(onClick = onClickLogged("reader.chapter") { onDone(); r.chapter(i, "touch") })
                        .heightIn(min = 48.dp).padding(start = 24.dp + 16.dp * (e?.depth ?: 0), end = 24.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(e?.title ?: stringResource(R.string.reader_chapter, i + 1), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (i == now) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

/** The very first time a document is open on this phone: where to tap, for 6 s. */
@Composable
private fun BoxScope.FirstHint(bar: Boolean) {
    var show by remember { mutableStateOf(!AppGraph.prefs.readerHintSeen) }
    if (!show) return
    LaunchedEffect(Unit) {
        AppGraph.prefs.readerHintSeen = true
        delay(6_000)
        show = false
    }
    LaunchedEffect(bar) { if (bar) show = false }
    Text(
        stringResource(R.string.reader_hint_phone), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 24.dp, end = 24.dp, bottom = 56.dp)
            .background(FerryTokens.surfaceContainerHigh, FerryTokens.shapeL).padding(PaddingValues(horizontal = 20.dp, vertical = 12.dp)).testTag("reader-hint"),
    )
}
