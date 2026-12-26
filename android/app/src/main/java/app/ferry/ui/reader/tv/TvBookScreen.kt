package app.ferry.ui.reader.tv

import android.annotation.SuppressLint
import android.view.KeyEvent
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import app.ferry.data.BookMath
import app.ferry.data.BookStore
import app.ferry.player.ResumeRule
import app.ferry.ui.common.TapLog
import app.ferry.ui.nav.Screen
import app.ferry.ui.reader.BookLoader
import app.ferry.ui.reader.BookSession
import app.ferry.ui.reader.BookUi
import app.ferry.ui.reader.PageRefused
import app.ferry.ui.theme.FerryTokens
import app.ferry.ui.tv.ControlBus
import app.ferry.ui.tv.TvKeys
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvMenuItem
import app.ferry.ui.tv.TvMenuKind
import app.ferry.ui.tv.TvStates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Ph30 (T21, design §5.5, M218) — the EPUB reader on the TV: a platform WebView with JavaScript, file and network
 * access off, fed only by [BookSession.respond]. ←/→ (↓/↑, ⏩/⏪) page by 0.92 × the height (`scrollBy`), the chapter
 * end goes on to the next spine item, the start back to the previous chapter's end. Text size 80–200 % (Menu › Text
 * size with ←/→, or the phone's Zoom control as "Text size"). The position `{spine, fraction, textZoom}` is saved on
 * every page turn and stop and restored after `onPageFinished` + one visual-state callback (retried once after
 * 300 ms). A renderer that dies (API 26+) or a chapter over 3 MB (API 25) shows "This book page is too big for this TV".
 * Back closes it ([cast] true: ends the cast). Chapter menu: slipped in 2.2 (B382, plan §5).
 */
@Composable
fun TvBookScreen(s: Screen.TvBook, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var ui by remember(s) { mutableStateOf<BookUi>(BookUi.Loading) }
    val gone = remember(s) { AtomicBoolean(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(s) {
        ui = withContext(Dispatchers.IO) { BookLoader.load(ctx.cacheDir, s, gone) }
        TvBookState.message = (ui as? BookUi.Message)?.let { ctx.getString(it.text) }
    }
    DisposableEffect(s) {
        TapLog.tap("book_open") // O14: every book open is answered by `book event=open result=` (G15)
        TvBookState.open(s.name)
        onDispose {
            gone.set(true)
            OpenBook.closeOwned(gone)
            TvBookState.close()
        }
    }
    val reader = (ui as? BookUi.Ready)?.let { r -> remember(r) { BookReader(r.session, s, scope, gone) } }
    DisposableEffect(reader) {
        if (reader != null) {
            OpenBook.set(gone, reader.session)
            TvBookState.reader = reader
        }
        onDispose { reader?.stop("close") }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { reader?.save("stop") }

    val statePart = TvStateV2(
        screen = if (s.cast) TvStateV2.SCREEN_CAST_DOC else TvStateV2.SCREEN_DOC, // a 2.1 phone sees a document; `book` says it is one
        kind = CastRequest.DOCUMENT,
        source = if (s.cast) TvStateV2.SOURCE_PHONE else TvStateV2.SOURCE_PC,
        title = reader?.session?.title ?: s.name,
        index = reader?.spine ?: 0,
        count = reader?.session?.chapters ?: 0,
        zoom = if (reader != null) ZoomInfo(true, reader.textZoom / 100.0, BookMath.ZOOM_MIN / 100.0, BookMath.ZOOM_MAX / 100.0, "text") else ZoomInfo(),
        page = reader?.let { PageInfo(it.spine + 1, it.session.chapters) },
        book = reader?.let { BookInfo(it.session.title, it.percent) },
    )
    TvStates.Publish("book", statePart)
    val res = ctx.resources
    TvMenu.Items(
        if (s.cast) "tv_cast_book" else "tv_book", TvMenuKind.BOOK,
        label = { item -> if (item == TvMenuItem.TEXT_SIZE) res.getString(R.string.tv_menu_text_size, reader?.textZoom ?: 100) else null },
        adjust = { item, dir ->
            if (item == TvMenuItem.TEXT_SIZE && reader != null) {
                reader.setZoom(reader.textZoom + dir * BookMath.ZOOM_STEP, "remote"); true
            } else false
        },
    ) { item ->
        if (item == TvMenuItem.TEXT_SIZE && reader != null) { // OK: one step up, after 200 % back to 80 %
            val next = if (reader.textZoom >= BookMath.ZOOM_MAX) BookMath.ZOOM_MIN else reader.textZoom + BookMath.ZOOM_STEP
            reader.setZoom(next, "remote")
        }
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
                        c.zoom == "in" -> r.setZoom(r.textZoom + BookMath.ZOOM_STEP, "phone")
                        c.zoom == "out" -> r.setZoom(r.textZoom - BookMath.ZOOM_STEP, "phone")
                        c.zoom == "fit" -> r.setZoom(100, "phone")
                    }
                }
                else -> {}
            }
            Unit
        }
    }
    BackHandler { onBack() }
    TvKeys.Handle { e ->
        val r = reader
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (down && r != null) r.next("key"); true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (down && r != null) r.prev("key"); true
            }
            else -> false
        }
    }

    Box(Modifier.fillMaxSize().background(FerryTokens.tvBackground).testTag("tv-book")) {
        when (val u = ui) {
            BookUi.Loading -> Text(
                stringResource(R.string.tv_doc_opening), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.Center),
            )
            is BookUi.Message -> BookMessage(stringResource(u.text))
            is BookUi.Ready -> {
                val r = reader!!
                val failed = r.failed
                if (failed != null) {
                    BookMessage(stringResource(failed))
                } else {
                    AndroidView(
                        factory = { c -> WebView(c).also { r.attach(it) } },
                        modifier = Modifier.fillMaxSize().padding(top = 64.dp, bottom = 72.dp).testTag("tv-book-web"),
                    )
                }
                // Mockup `tv-epub`: title top left, text size top right, footer "Chapter 3 of 21", bar, "34 %".
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 48.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(r.session.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        modifier = Modifier.weight(1f).testTag("tv-book-title"))
                    Text(stringResource(R.string.tv_menu_text_size, r.textZoom), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, FerryTokens.shapeXl).padding(horizontal = 18.dp, vertical = 6.dp))
                }
                val footer = stringResource(R.string.tv_book_footer, r.spine + 1, r.session.chapters, r.percent)
                LaunchedEffect(footer) { TvBookState.footer = footer }
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 48.dp, vertical = 18.dp).testTag("tv-book-footer"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.tv_book_chapter, r.spine + 1, r.session.chapters), fontSize = 26.sp, color = MaterialTheme.colorScheme.onSurface)
                    Box(Modifier.weight(1f).padding(horizontal = 24.dp).height(8.dp).background(MaterialTheme.colorScheme.surfaceVariant, FerryTokens.shapeXl)) {
                        Box(Modifier.fillMaxWidth(r.percent / 100f).fillMaxHeight().background(MaterialTheme.colorScheme.primary, FerryTokens.shapeXl))
                    }
                    Text("${r.percent} %", fontSize = 26.sp, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.BookMessage(text: String) {
    LaunchedEffect(text) { TvBookState.message = text }
    Text(
        text, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.align(Alignment.Center).padding(48.dp).testTag("tv-book-message"),
    )
}

/**
 * The reader's moving parts (main thread): the WebView, the position and the text size. Kept out of the composable so
 * tests can drive it ([TvBookState.reader]) and so the WebViewClient has one owner.
 */
class BookReader(val session: BookSession, private val s: Screen.TvBook, private val scope: CoroutineScope, private val gone: AtomicBoolean) {
    var spine by mutableIntStateOf(0)
        private set
    /** Where in the chapter (0 = top, 1 = end); the last measured or the one to restore. */
    var fraction by mutableFloatStateOf(0f)
        private set
    var textZoom by mutableIntStateOf(100)
        private set
    /** A page that can't be shown (message resource), null = the WebView is on show. */
    var failed by mutableStateOf<Int?>(null)
        private set
    val percent: Int get() = BookMath.percent(spine, fraction, session.chapters)

    private var web: WebView? = null
    private var restoreId = 0L
    private var lastLogged = -1

    init {
        AppGraph.books.get(session.key)?.let { p ->
            spine = p.spine.coerceIn(0, session.chapters - 1)
            fraction = p.fraction.coerceIn(0f, 1f)
            textZoom = BookMath.clampZoom(p.textZoom)
        }
        TvBookState.update(this, ready = false)
    }

    private val client = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val r = session.respond(request.url.toString())
            TvBookState.served(request.url.toString(), r.statusCode)
            return r
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // Links inside the book: a chapter of this book is opened by us; anything else is ignored.
            session.spineIndexOf(request.url.toString())?.let { i -> view.post { open(i, 0f, "link") } }
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== web) return
            val id = ++restoreId
            view.postVisualStateCallback(id, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (requestId != restoreId || view !== web) return
                    scrollToFraction(view)
                    view.postDelayed({ // retry once: the content height may not be final at the first callback
                        if (requestId == restoreId && view === web) {
                            scrollToFraction(view)
                            TvBookState.update(this@BookReader, ready = true)
                        }
                    }, 300)
                }
            })
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // M218(2): the renderer died (a page too big for the stick): no crash, a message instead.
            AppGraph.event("book", "event" to "page", "result" to "renderer_gone", "spine" to spine)
            if (view === web) web = null
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            view.destroy()
            failed = R.string.tv_book_page_too_big
            TvBookState.message = AppGraph.app.getString(R.string.tv_book_page_too_big)
            return true
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    fun attach(w: WebView) {
        with(w.settings) {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            blockNetworkLoads = true
            setGeolocationEnabled(false)
            domStorageEnabled = false
            saveFormData = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            textZoom = this@BookReader.textZoom
        }
        w.isFocusable = false
        w.isFocusableInTouchMode = false
        w.setBackgroundColor(app.ferry.ui.theme.FerryPalette.background.toInt()) // design §5.5 reader background
        w.isVerticalScrollBarEnabled = false
        w.webViewClient = client
        web = w
        TvBookState.settings = BookSettingsSnapshot.of(w.settings, w.isFocusable)
        open(spine, fraction, "start")
    }

    /** Opens chapter [i] at [at] (0 top, 1 end) after checking it can be shown. */
    fun open(i: Int, at: Float, how: String) {
        if (i !in 0 until session.chapters) return
        spine = i
        fraction = at
        TvBookState.update(this, ready = false)
        scope.launch {
            val problem = withContext(Dispatchers.IO) {
                try {
                    session.chapterHtml(i)
                    null
                } catch (e: PageRefused) {
                    e.why
                } catch (e: java.io.IOException) {
                    "io"
                }
            }
            if (gone.get()) return@launch
            if (problem != null) {
                AppGraph.event("book", "event" to "page", "result" to problem, "spine" to i)
                failed = if (problem == "io") R.string.tv_book_broken else R.string.tv_book_page_too_big
                TvBookState.message = AppGraph.app.getString(failed!!)
                return@launch
            }
            web?.loadUrl(session.chapterUrl(i))
            if (how != "start") save(how)
        }
    }

    private fun range(v: WebView): Int {
        @Suppress("DEPRECATION") val scale = v.scale
        return (v.contentHeight * scale).toInt() - v.height
    }

    private fun scrollToFraction(v: WebView) {
        val r = range(v)
        v.scrollTo(0, if (r > 0) (fraction * r).roundToInt() else 0)
    }

    private fun measure(v: WebView) {
        if (!v.isAttachedToWindow || v.height <= 0 || v.contentHeight <= 0) return // leaving: keep the last place
        val r = range(v)
        fraction = if (r > 0) (v.scrollY.toFloat() / r).coerceIn(0f, 1f) else 0f
    }

    fun next(how: String) {
        val v = web ?: return
        if (TvBookState.ready && v.canScrollVertically(1)) {
            v.scrollBy(0, (v.height * BookMath.PAGE).toInt())
            v.post { if (v === web) save(how) } // save() measures the new place
        } else if (TvBookState.ready && spine < session.chapters - 1) {
            open(spine + 1, 0f, how)
        }
    }

    fun prev(how: String) {
        val v = web ?: return
        if (TvBookState.ready && v.canScrollVertically(-1)) {
            v.scrollBy(0, -(v.height * BookMath.PAGE).toInt())
            v.post { if (v === web) save(how) } // save() measures the new place
        } else if (TvBookState.ready && spine > 0) {
            open(spine - 1, 1f, how)
        }
    }

    fun setZoom(z: Int, src: String) {
        val nz = BookMath.clampZoom(z)
        if (nz == textZoom) return
        web?.let { measure(it) }
        textZoom = nz
        val v = web
        if (v != null) {
            v.settings.textZoom = nz
            v.postDelayed({ if (v === web) scrollToFraction(v); TvBookState.update(this, TvBookState.ready) }, 300)
        }
        AppGraph.event("book", "event" to "zoom", "zoom" to nz, "src" to src)
        save("zoom")
    }

    /** Saves `{spine, fraction, textZoom}` (B14: every page turn and every stop). */
    fun save(why: String) {
        web?.let { if (TvBookState.ready) measure(it) }
        val pos = BookStore.Pos(spine, fraction, textZoom, System.currentTimeMillis(), session.chapters)
        AppGraph.books.save(session.key, pos, s.path?.let { ResumeRule.Item(s.name, it) })
        TvBookState.update(this, TvBookState.ready)
        if (why != "stop" && why != "close" && why != "zoom") {
            val pct = pos.percent
            if (pct != lastLogged) {
                lastLogged = pct
                AppGraph.event("book", "event" to "page", "spine" to spine, "pct" to pct)
            }
        }
    }

    fun stop(why: String) {
        save(why)
        AppGraph.event("book", "event" to "close", "spine" to spine, "pct" to percent)
        web?.let { v ->
            web = null
            (v.parent as? android.view.ViewGroup)?.removeView(v)
            v.destroy()
        }
        if (TvBookState.reader === this) TvBookState.reader = null
    }
}

/** The WebView settings as the reader set them (EpubReaderTest asserts them, design §5.5). */
data class BookSettingsSnapshot(
    val js: Boolean, val fileAccess: Boolean, val contentAccess: Boolean, val fileFromFile: Boolean, val universal: Boolean,
    val blockNetwork: Boolean, val domStorage: Boolean, val multipleWindows: Boolean, val mixedContent: Int, val focusable: Boolean,
) {
    companion object {
        @Suppress("DEPRECATION")
        fun of(s: WebSettings, focusable: Boolean) = BookSettingsSnapshot(
            s.javaScriptEnabled, s.allowFileAccess, s.allowContentAccess, s.allowFileAccessFromFileURLs, s.allowUniversalAccessFromFileURLs,
            s.blockNetworkLoads, s.domStorageEnabled, s.supportMultipleWindows(), s.mixedContentMode, focusable,
        )
    }
}

/** One open book (CS13 owner pattern, as `OpenPdf`): a new book or leaving the reader closes the zip. */
object OpenBook {
    private var owner: Any? = null
    private var session: BookSession? = null

    @Synchronized
    fun set(o: Any, s: BookSession) {
        if (session !== s) session?.let { runCatching { it.close() } }
        owner = o
        session = s
    }

    @Synchronized
    fun closeOwned(o: Any) {
        if (owner === o) {
            session?.let { runCatching { it.close() } }
            session = null
            owner = null
        }
    }
}

/** Test evidence (main thread writes). */
object TvBookState {
    @Volatile var isOpen = false
    @Volatile var name: String? = null
    @Volatile var message: String? = null
    @Volatile var footer: String? = null
    @Volatile var ready = false
    @Volatile var spine = 0
    @Volatile var chapters = 0
    @Volatile var fraction = 0f
    @Volatile var textZoom = 100
    @Volatile var settings: BookSettingsSnapshot? = null
    @Volatile var reader: BookReader? = null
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
        fraction = 0f
        settings = null
        requests.clear()
    }

    fun update(r: BookReader, ready: Boolean) {
        this.ready = ready
        spine = r.spine
        chapters = r.session.chapters
        fraction = r.fraction
        textZoom = r.textZoom
    }

    fun served(url: String, status: Int) {
        if (requests.size > 50) requests.removeAt(0)
        requests += url to status
    }

    fun close() {
        isOpen = false
        ready = false
    }
}
