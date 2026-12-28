package app.ferry.ui.reader

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.reader.PageMath
import app.ferry.core.reader.TextSizes
import app.ferry.core.reader.TocEntry
import app.ferry.core.reader.TocParser
import app.ferry.data.BookMath
import app.ferry.data.BookStore
import app.ferry.player.ResumeRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * 2.3 Ph55 (D§8.2): the reader's moving parts for a book or a text on TV and phone (main thread): the WebView, the page
 * and the text size. Pages are the columns of one part (chapter); turning one is a scroll to an exact place. The page
 * number is Ferry's own and is never read back from the WebView. Kept out of the composable so tests can drive it and
 * the WebViewClient has one owner.
 */
class PagedReader(val source: PagedSource, private val item: ResumeRule.Item?, private val scope: CoroutineScope, private val gone: AtomicBoolean,
    /** What 100 % means here: 1 = 22 CSS px, right for a TV across the room; the phone is held closer (Ph57). */
    private val sizeOf100: Float = 1f,
) {
    var part by mutableIntStateOf(0)
        private set
    /** The page on show, from 0, of [pages]; 0 pages = a chapter without columns, only the percent is known. */
    var page by mutableIntStateOf(0)
        private set
    var pages by mutableIntStateOf(0)
        private set
    /** Where in the part (0 = start, 1 = end), as it is kept. */
    var fraction by mutableFloatStateOf(0f)
        private set
    var textZoom by mutableIntStateOf(100)
        private set
    /** The page is on show; while it isn't, the screen covers the text area. */
    var ready by mutableStateOf(false)
        private set
    /** A page that can't be shown (message resource), null = the WebView is on show. */
    var failed by mutableStateOf<Int?>(null)
        private set
    val parts: Int get() = source.parts
    val percent: Int get() = BookMath.percent(part, fraction, source.parts)
    /** The entry of the book's chapter list the reader is in (-1 = none). */
    val chapterNow: Int get() = TocParser.current(source.toc, part)

    /** Tests: every address the WebView asked for and its answer. */
    var onServed: ((String, Int) -> Unit)? = null
    /** Tests: after every change of what the fields above say. */
    var onChange: (() -> Unit)? = null

    var web: PagedWebView? = null
        private set
    private var area: PageMath.Area? = null
    private var layout = PageMath.Pages(1, 0.0)
    private val main = Handler(Looper.getMainLooper())

    /** The place to go to when the part is laid out: not what is kept for the last page (`PageMath.kept`). */
    private var place = 0f
    private var jumpId: String? = null
    /** The part is shown without columns (page limit of an old WebView). */
    private var plain = false
    /** Loads are counted: the address carries the number, so the same place twice still moves (proof 1d). */
    private var loads = 0
    /** From [open] until the WebView says the part is loaded. */
    private var loading = false
    /** Every new layout to wait for has a number; an older one's answers are dropped. */
    private var round = 0
    private var lastLogged = -1

    /** CO301: the last place that was really on show: only that one is kept, never a chapter that can't be shown. */
    private var shownPart = 0
    private var shownAt = 0f
    private var opened = "start"

    /** Counts the WebViews: after a message the text area is made anew. */
    var view by mutableIntStateOf(0)
        private set

    init {
        AppGraph.books.get(source.key)?.let { p ->
            part = p.spine.coerceIn(0, source.parts - 1)
            fraction = p.fraction.coerceIn(0f, 1f)
            textZoom = TextSizes.nearest(p.textZoom)
        }
        place = fraction
        shownPart = part
        shownAt = fraction
    }

    private val client = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val r = source.respond(request.url.toString())
            onServed?.invoke(request.url.toString(), r.statusCode)
            return r
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // A tapped link inside the document is opened by us; anything else, also a page that wants to go on by itself, is ignored.
            val url = request.url
            if (request.hasGesture()) source.partOf(url.toString())?.let { i -> main.post { if (view === web) open(i, 0f, url.fragment, "link") } }
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== web || !loading || !url.substringBefore('#').endsWith("j=$loads")) return
            loading = false
            settleSoon()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // M218(2): the renderer died (a page too big for the stick): no crash, a message instead.
            AppGraph.event("book", "event" to "page", "result" to "renderer_gone", "kind" to source.kind, "spine" to part)
            if (view === web) {
                web = null
                fail(R.string.reader_cant_show)
            }
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
            return true
        }
    }

    /** The WebView's settings for the tests. */
    var settings: BookSettingsSnapshot? = null
        private set

    /** [w] is the text area [a]; the document opens as soon as the view has that size. */
    fun attach(w: PagedWebView, a: PageMath.Area) {
        w.lock(webZoom)
        // Exact, also inside Compose: with its default WRAP_CONTENT the WebView takes 100vh as 0 and no page has columns (B626).
        w.layoutParams = ViewGroup.LayoutParams(a.width, a.height)
        w.webViewClient = client
        web = w
        area = a
        settings = BookSettingsSnapshot.of(w.settings, w.isFocusable)
        if (!versionLogged) {
            versionLogged = true
            val v = Regex("Chrome/([\\d.]+)").find(w.settings.userAgentString.orEmpty())?.groupValues?.get(1)
            AppGraph.event("book", "event" to "view", "webview" to (v ?: "unknown"))
        }
        var first = true
        w.onSized = { width, height ->
            if (first && width == a.width && height == a.height) {
                first = false
                main.post { if (w === web) open(part, place, jumpId, opened) }
            }
        }
    }

    private val webZoom: Int get() = (textZoom * sizeOf100).roundToInt()

    /** [w] leaves the screen (the phone was turned: another one of the new size takes its place). The place is kept. */
    fun detach(w: PagedWebView) {
        w.onSized = null
        if (web === w) {
            web = null
            cover()
        }
        (w.parent as? ViewGroup)?.removeView(w)
        w.destroy()
    }

    /** No WebView on this device, or it can't be made. */
    fun noWebView(e: Throwable) {
        AppGraph.log("reader", "no WebView: $e")
        AppGraph.event("book", "event" to "page", "result" to "no_webview", "kind" to source.kind)
        fail(R.string.reader_cant_show)
    }

    private fun fail(text: Int) {
        round++
        loading = false
        ready = false
        failed = text
        onChange?.invoke()
    }

    /** Opens part [i] at [at] (0 start, 1 end) or at the element [id], after checking it can be shown. */
    fun open(i: Int, at: Float, id: String?, how: String) {
        if (i !in 0 until source.parts) return
        val again = failed != null
        part = i
        opened = how
        place = at
        jumpId = id
        fraction = at
        page = 0
        pages = 0
        plain = false
        if (again) { // on from the message: a new WebView opens this place as soon as it has its size
            web?.let(::detach)
            view++
            failed = null
            onChange?.invoke()
            return
        }
        startLoading()
        val mine = round
        scope.launch {
            val problem = withContext(Dispatchers.IO) {
                try {
                    source.check(i)
                    null
                } catch (e: PageRefused) {
                    e.why
                } catch (e: java.io.IOException) {
                    "io"
                }
            }
            if (gone.get() || mine != round) return@launch
            if (problem != null) {
                AppGraph.event("book", "event" to "page", "result" to problem, "kind" to source.kind, "spine" to i)
                fail(if (problem == "io") R.string.reader_part_broken else R.string.tv_book_page_too_big)
                return@launch
            }
            load()
        }
    }

    private fun cover() {
        dragged = null
        slider?.cancel()
        slider = null
        round++
        ready = false
        onChange?.invoke()
    }

    private fun startLoading() {
        loads++
        loading = true
        cover()
    }

    private fun load() {
        val w = web ?: return
        val mine = round
        val id = jumpId?.let { "#" + android.net.Uri.encode(it) }.orEmpty()
        w.loadUrl(ReaderPages.ORIGIN + source.path(part) + "?" + (if (plain) ReaderPages.PLAIN + "&" else "") + "j=$loads" + id)
        main.postDelayed({
            if (mine == round && loading && web === w) {
                AppGraph.event("book", "event" to "page", "result" to "timeout", "kind" to source.kind, "spine" to part)
                fail(R.string.reader_cant_show)
            }
        }, LOAD_MS)
    }

    /** The new layout is there when the WebView says so; before, the old range may still answer (proof 1c). */
    private fun settleSoon() {
        val w = web ?: return
        val mine = ++round
        var went = false
        val go = {
            if (!went && mine == round && w === web) {
                went = true
                settle(w, mine, SystemClock.uptimeMillis(), -1, -1)
            }
        }
        w.postVisualStateCallback(mine.toLong(), object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) = go()
        })
        main.postDelayed(go, VISUAL_MS)
    }

    /** Ready = the same range twice, 50 ms apart; a jump may take a moment longer to move. */
    private fun settle(w: PagedWebView, mine: Int, since: Long, range: Int, x: Int) {
        if (mine != round || w !== web) return
        val r = w.rangeX
        val at = w.scrollX
        val waited = SystemClock.uptimeMillis() - since
        val still = r > 0 && r == range && at == x && (jumpId == null || at > 0 || waited >= JUMP_MS)
        if (still || waited >= RANGE_MS) arrived(w, r) else main.postDelayed({ settle(w, mine, since, r, at) }, 50)
    }

    @Suppress("DEPRECATION")
    private fun contentPx(w: WebView) = (w.contentHeight * w.scale).toInt()

    private fun arrived(w: PagedWebView, range: Int) {
        val a = area ?: return
        if (!plain && PageMath.overLimit(contentPx(w), w.height)) { // more than an old WebView can put into columns
            AppGraph.event("book", "event" to "view", "why" to "no_columns", "kind" to source.kind, "spine" to part)
            plain = true
            startLoading()
            load()
            return
        }
        val id = jumpId
        jumpId = null
        if (plain) {
            pages = 0
            page = 0
            // An id's own scroll stays; the place is taken from there.
            if (id == null) w.scrollTo(0, (place * rangeY(w)).toInt()) else place = placeY(w)
            fraction = place
        } else {
            layout = PageMath.pages(range, a)
            pages = layout.count
            page = if (id != null) layout.at(w.scrollX) else PageMath.pageOf(place, pages)
            if (id != null) place = PageMath.place(page, pages)
            w.scrollTo(layout.x(page), 0)
            fraction = PageMath.kept(page, pages, part == source.parts - 1)
        }
        val mine = round
        main.postDelayed({ // the page has been drawn at its place once
            if (mine == round && w === web) {
                ready = true
                onChange?.invoke()
                save(if (opened == "start") "shown" else opened)
                opened = "start"
            }
        }, 50)
    }

    private fun rangeY(w: PagedWebView) = (contentPx(w) - w.height).coerceAtLeast(0)
    private fun placeY(w: PagedWebView) = rangeY(w).let { if (it > 0) (w.scrollY.toFloat() / it).coerceIn(0f, 1f) else 0f }

    /** [held] = the key is held down: no slide. */
    fun next(how: String, held: Boolean = false) = turn(1, how, held)
    fun prev(how: String, held: Boolean = false) = turn(-1, how, held)

    private fun turn(dir: Int, how: String, held: Boolean) {
        if (failed != null) return open(part + dir, if (dir > 0) 0f else 1f, null, how)
        val w = web ?: return
        if (!ready) return
        when {
            plain && w.canScrollVertically(dir) -> {
                w.scrollBy(0, dir * (w.height * BookMath.PAGE).toInt())
                w.scrollTo(0, w.scrollY.coerceIn(0, rangeY(w)))
                place = placeY(w)
                fraction = place
                save(how)
            }
            !plain && page + dir in 0 until pages -> show(page + dir, how, slide = !held)
            part + dir in 0 until source.parts -> open(part + dir, if (dir > 0) 0f else 1f, null, how)
        }
    }

    /** The part has no pages (old WebView): it is moved up and down. */
    val scrolled: Boolean get() = plain

    /** Where the finger has dragged the page to; null = nobody drags. */
    private var dragged: Int? = null

    /** The phone: the page follows the finger, [dx] px from where it was put down; as far as the pages beside it. */
    fun drag(dx: Float) {
        val w = web ?: return
        if (!ready || plain) return
        slider?.cancel()
        slider = null
        val x = (layout.x(page) - dx.roundToInt()).coerceIn(layout.x((page - 1).coerceAtLeast(0)), layout.x((page + 1).coerceAtMost(pages - 1)))
        dragged = x
        w.scrollTo(x, 0)
    }

    /** The finger let go: on to the next page ([dir] 1), back to the one before (-1), or this page again (0). */
    fun drop(dir: Int, how: String) {
        if (dir != 0) turn(dir, how, held = false)
        val x = dragged ?: return
        dragged = null
        val w = web ?: return
        if (ready && !plain) { if (PageSlide.on()) slide(w, x, layout.x(page)) else w.scrollTo(layout.x(page), 0) }
    }

    /** A part without pages follows the finger up and down. */
    fun scrollBy(dy: Float) {
        val w = web ?: return
        if (!ready || !plain) return
        w.scrollTo(0, (w.scrollY + dy.roundToInt()).coerceIn(0, rangeY(w)))
        place = placeY(w)
        fraction = place
    }

    /** Another page of the part on show. */
    private fun show(to: Int, how: String, slide: Boolean = false) {
        val w = web ?: return
        val from = dragged ?: layout.x(page)
        dragged = null
        page = to
        slider?.cancel() // a turn while one still slides: this one starts where that one was going
        slider = null
        if (slide && PageSlide.on()) slide(w, from, layout.x(to)) else w.scrollTo(layout.x(to), 0)
        place = PageMath.place(to, pages)
        fraction = PageMath.kept(to, pages, part == source.parts - 1)
        save(how)
    }

    private var slider: ValueAnimator? = null

    /** D§8.8: the next page follows the one on show; the first turns are timed in the log. */
    private fun slide(w: PagedWebView, from: Int, to: Int) {
        var last = 0L
        var slowest = 0L
        slider = ValueAnimator.ofInt(from, to).apply {
            duration = PageSlide.MS
            addUpdateListener {
                val now = System.nanoTime()
                if (last > 0) slowest = maxOf(slowest, now - last)
                last = now
                if (w === web) w.scrollTo(it.animatedValue as Int, 0)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    if (slider === a && w === web) w.scrollTo(to, 0)
                    if (slowest > 0 && PageSlide.timed < PageSlide.TIMED) {
                        PageSlide.timed++
                        AppGraph.event("book", "event" to "turn", "slowest_ms" to slowest / 1_000_000, "kind" to source.kind)
                    }
                }
            })
            start()
        }
    }

    /** "Go to": [percent] of the whole document. */
    fun goTo(percent: Int, src: String) {
        val (p, at) = PageMath.goTo(percent, source.parts)
        AppGraph.event("book", "event" to "goto", "pct" to percent, "kind" to source.kind, "src" to src)
        if (p == part && ready && !plain) show(PageMath.pageOf(at, pages), "goto") else open(p, at, null, "goto")
    }

    /** A line of the chapter list: of the book's own, else chapter [i] of "Chapter 1…n". */
    fun chapter(i: Int, src: String) {
        val e: TocEntry? = source.toc.getOrNull(i)
        AppGraph.event("book", "event" to "chapter", "spine" to (e?.spine ?: i), "src" to src)
        if (e != null) open(e.spine, 0f, e.id, "chapter") else if (source.toc.isEmpty()) open(i, 0f, null, "chapter")
    }

    /** Text size [z] % (goes to the nearest step); the place stays about the same, up and down again exactly. */
    fun setZoom(z: Int, src: String) {
        val nz = TextSizes.nearest(z)
        if (nz == textZoom || failed != null) return
        textZoom = nz
        AppGraph.event("book", "event" to "size", "zoom" to nz, "kind" to source.kind, "src" to src)
        val w = web
        if (w != null) {
            w.settings.textZoom = webZoom
            when {
                loading -> {} // the page being loaded comes in the new size
                plain -> open(part, place, null, "size") // it may fit into columns now
                else -> { cover(); settleSoon() }
            }
        }
        save("size")
    }

    /** Keeps `{part, place, text size}` (B14: every page turn and every stop). */
    fun save(why: String) {
        if (ready) {
            shownPart = part
            shownAt = fraction
        }
        val pos = BookStore.Pos(shownPart, shownAt, textZoom, System.currentTimeMillis(), source.parts)
        AppGraph.books.save(source.key, pos, item)
        onChange?.invoke()
        if (why != "stop" && why != "close" && why != "size" && why != "shown") {
            val pct = pos.percent
            if (pct != lastLogged) {
                lastLogged = pct
                AppGraph.event("book", "event" to "page", "spine" to shownPart, "pct" to pct, "kind" to source.kind)
            }
        }
    }

    fun stop(why: String) {
        save(why)
        AppGraph.event("book", "event" to "close", "spine" to part, "pct" to percent, "kind" to source.kind)
        round++
        slider?.cancel()
        slider = null
        web?.let { v ->
            web = null
            v.onSized = null
            (v.parent as? ViewGroup)?.removeView(v)
            v.destroy()
        }
    }

    private companion object {
        /** A part that hasn't loaded by then never will (a 3 MB chapter takes a few seconds). */
        const val LOAD_MS = 60_000L
        const val VISUAL_MS = 10_000L
        const val RANGE_MS = 3_000L
        const val JUMP_MS = 400L
        var versionLogged = false
    }
}

/** The page turn (D§8.8): one constant for the whole reader; 0 = turns are instant (if the stick is too slow). */
object PageSlide {
    const val MS = 180L

    /** The first turns after a start are timed (`book event=turn`). */
    const val TIMED = 5
    var timed = 0

    /** Not when the device's animations are off. */
    fun on(): Boolean = MS > 0 && android.provider.Settings.Global.getFloat(
        AppGraph.app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
}
