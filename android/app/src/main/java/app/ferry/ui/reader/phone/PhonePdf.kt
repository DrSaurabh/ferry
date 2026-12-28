package app.ferry.ui.reader.phone

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.data.BookMath
import app.ferry.data.BookStore
import app.ferry.ui.common.ZoomMath
import app.ferry.ui.common.ZoomState
import app.ferry.ui.reader.PdfPages
import app.ferry.ui.reader.PdfViewportMath
import app.ferry.ui.theme.FerryTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Design §8.3: at most 5×, a double tap 2.5×; drawn again sharp so long after the last move. */
private const val MAX_ZOOM = 5f
private const val DOUBLE = 2.5f
private const val SHARP_MS = 150L

/** In "Full width" a tap on the right third goes down by the screen less 10 %, then to the next page. */
private const val READ_ON = 0.9f

/** 2.3 Ph57: where the phone is in a PDF; its place is kept as on the TV (`BookStore`: page; "Full width" = 200). Main thread. */
class PdfState(val pages: PdfPages, private val key: String) {
    val count: Int = pages.count
    var page by mutableIntStateOf(0)
        private set
    var full by mutableStateOf(false)

    /** "Full width" would show more than "Whole page" does. */
    var canFill by mutableStateOf(false)

    /** The page on show has been drawn. */
    var shown by mutableStateOf(false)
    var failed by mutableStateOf<Int?>(null)

    /** Where the pager is asked to go; every ask counts, also to the same page. */
    var ask by mutableStateOf<Ask?>(null)
        private set
    /** The page a turn is on its way to: a second tap goes on from there. */
    var heading: Int? = null
    class Ask(val page: Int, val slide: Boolean, val fromEnd: Boolean)

    /** The bar's **Zoom** was pressed. */
    var zoomAsk by mutableIntStateOf(0)

    /** The zoom of the page on show (tests, reading on). */
    var zoom: ZoomState? = null
    var base = 1f
    var viewH = 0f

    val percent: Int get() = BookMath.percent(page, if (page == count - 1) 1f else 0f, count)

    init {
        AppGraph.books.get(key)?.let {
            page = it.spine.coerceIn(0, count - 1)
            full = it.textZoom == FULL
        }
    }

    fun turn(dir: Int) {
        if (failed != null) return onward(page + dir)
        val z = zoom
        if (heading == null && full && z != null && abs(z.scale - base) < 0.01f) {
            val before = z.offsetY
            z.panBy(0f, -dir * viewH * READ_ON)
            if (abs(z.offsetY - before) > 1f) return
        }
        val to = (heading ?: page) + dir
        if (to !in 0 until count) return
        heading = to
        ask = Ask(to, slide = true, fromEnd = dir < 0)
    }

    fun goTo(to: Int, src: String) {
        AppGraph.event("book", "event" to "goto", "pct" to BookMath.percent(to, 0f, count), "kind" to "pdf", "src" to src)
        if (failed != null) return onward(to)
        ask = Ask(to.coerceIn(0, count - 1), slide = false, fromEnd = false)
    }

    /** From the message about one page that can't be drawn to another page (CO304): the pager is made anew there. */
    private fun onward(to: Int) {
        if (to !in 0 until count || to == page) return
        page = to
        ask = null
        heading = null
        zoom = null
        shown = false
        failed = null
        save()
    }

    fun arrived(at: Int) {
        if (at == page) return
        page = at
        save()
    }

    fun save() = AppGraph.books.save(key, BookStore.Pos(page, if (page == count - 1) 1f else 0f, if (full) FULL else WHOLE, System.currentTimeMillis(), count))

    fun stop() {
        save()
        AppGraph.event("book", "event" to "close", "spine" to page, "pct" to percent, "kind" to "pdf")
    }

    private companion object {
        const val WHOLE = 100
        const val FULL = 200
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhonePdf(st: PdfState, spoken: Modifier, onTap: (Float) -> Unit) {
    val pager = rememberPagerState(initialPage = st.page) { st.count }
    LaunchedEffect(pager.settledPage) { st.arrived(pager.settledPage) }
    LaunchedEffect(st.ask) {
        val a = st.ask ?: return@LaunchedEffect
        try {
            if (a.slide) pager.animateScrollToPage(a.page) else pager.scrollToPage(a.page)
        } finally {
            if (currentCoroutineContext().isActive) st.heading = null // there, or a finger took over
        }
    }
    Box(Modifier.fillMaxSize().then(spoken).testTag("reader-pdf")) {
        // As in a book (PhonePages): a fifth of the page is enough. The pager's own rule is half a page unless the finger is quick.
        val fling = PagerDefaults.flingBehavior(pager, snapPositionalThreshold = FAR)
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, flingBehavior = fling, key = { it }) { i ->
            PdfSheet(st, i, i == pager.settledPage, onTap)
        }
    }
}

/** A drawn piece of the page and the zoom it was drawn for. */
private class Drawn(val bitmap: Bitmap, val cut: PdfViewportMath.Cut, val scale: Float, val x: Float, val y: Float)

/**
 * One page: the whole of it is drawn once and moved with the fingers; when they rest, what is on show is drawn again in the
 * screen's own pixels.
 */
@Composable
private fun PdfSheet(st: PdfState, i: Int, current: Boolean, onTap: (Float) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val vw = constraints.maxWidth.toFloat()
        val vh = constraints.maxHeight.toFloat()
        val zoom = remember { ZoomState(MAX_ZOOM) }
        var size by remember { mutableStateOf<Pair<Float, Float>?>(null) }
        var whole by remember { mutableStateOf<Drawn?>(null) }
        var sharp by remember { mutableStateOf<Drawn?>(null) }
        var base by remember { mutableStateOf(1f) }
        var bad by remember { mutableStateOf(false) }
        val tap by rememberUpdatedState(onTap)
        val scope = rememberCoroutineScope()

        suspend fun draw(w: Float, h: Float, scale: Float, x: Float, y: Float): Drawn? = try {
            val cut = PdfViewportMath.cut(vw, vh, w, h, scale, x, y)
            withContext(Dispatchers.IO) { Drawn(st.pages.draw(i, cut.v), cut, scale, x, y) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) { // a damaged page, or the document was closed
            currentCoroutineContext().ensureActive()
            AppGraph.log("reader", "pdf page not drawn: ${e.javaClass.simpleName}")
            null
        }

        /** Said when the page is the one on show: it is drawn while the page before it is still read. */
        fun cantShow() { bad = true }
        LaunchedEffect(current, bad) {
            if (!current || !bad) return@LaunchedEffect
            AppGraph.event("preview", "event" to "failed", "kind" to "pdf", "reason" to "page")
            st.failed = R.string.reader_page_broken
        }

        /** The page as it opens: whole, or as wide as the screen from its top (or end, when coming back to it). */
        fun lay(end: Boolean) {
            val (w, h) = size ?: return
            base = if (st.full) PdfViewportMath.fullWidth(vw, vh, w, h) else 1f
            zoom.fit()
            zoom.zoomTo(base)
            zoom.panBy(0f, if (end) -1e6f else 1e6f)
        }

        fun fromBehind() = st.ask?.let { it.page == i && it.fromEnd } ?: false

        LaunchedEffect(vw, vh) {
            val s = try {
                size ?: withContext(Dispatchers.IO) { st.pages.size(i) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@LaunchedEffect cantShow()
            }
            size = s
            zoom.setSizes(vw, vh, s.first, s.second)
            sharp = null
            whole = null
            lay(end = !current && fromBehind())
            whole = draw(s.first, s.second, 1f, 0f, 0f) ?: return@LaunchedEffect cantShow()
        }
        LaunchedEffect(st.full) { lay(end = false) }
        // A page that isn't on show waits at its start; one that is asked for from behind, at its end.
        LaunchedEffect(current, st.ask) { if (!current) lay(end = fromBehind()) }
        if (current) {
            LaunchedEffect(size, vw, vh, base) {
                val (w, h) = size ?: return@LaunchedEffect
                st.zoom = zoom
                st.base = base
                st.viewH = vh
                st.canFill = PdfViewportMath.fullWidth(vw, vh, w, h) > 1.05f
            }
            LaunchedEffect(whole != null) { if (whole != null) st.shown = true }
        }

        fun toggle(at: Offset) {
            if (zoom.scale > base + 0.01f) {
                zoom.zoomTo(base)
            } else {
                val before = zoom.scale
                zoom.zoomTo(maxOf(DOUBLE, base * 1.5f))
                val k = zoom.scale / before - 1
                zoom.panBy(-(at.x - vw / 2 - zoom.offsetX) * k, -(at.y - vh / 2 - zoom.offsetY) * k) // what was tapped stays under the finger
            }
        }
        val asked = remember { intArrayOf(st.zoomAsk) }
        LaunchedEffect(st.zoomAsk) {
            if (current && asked[0] != st.zoomAsk) toggle(Offset(vw / 2, vh / 2))
            asked[0] = st.zoomAsk
        }
        LaunchedEffect(current, size, zoom.scale, zoom.offsetX, zoom.offsetY, vw, vh) {
            val (w, h) = size ?: return@LaunchedEffect
            if (zoom.scale <= 1.01f) {
                sharp = null
                return@LaunchedEffect
            }
            delay(SHARP_MS)
            sharp = draw(w, h, zoom.scale, zoom.offsetX, zoom.offsetY) // no room for it: the page stays as it is
        }

        // The page itself moves with the finger when the pager turns it: only on the screen does one see that it was a swipe.
        val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
        fun onScreen(p: Offset) = place[0]?.takeIf { it.isAttached }?.localToRoot(p) ?: p
        Box(
            Modifier.fillMaxSize().onGloballyPositioned { place[0] = it }.pointerInput(vw, vh) {
                var single: Job? = null
                var tappedAt = 0L
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val from = onScreen(down.position)
                    var fingers = 1
                    var moved = false
                    var total = Offset.Zero
                    var up = down.uptimeMillis
                    do {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.count { it.pressed }
                        fingers = maxOf(fingers, pressed)
                        val pan = ev.calculatePan()
                        total += pan
                        if (pressed > 1) {
                            val c = ev.calculateCentroid()
                            val before = zoom.scale
                            zoom.zoomBy(ev.calculateZoom())
                            val k = zoom.scale / before - 1
                            zoom.panBy(pan.x - (c.x - vw / 2 - zoom.offsetX) * k, pan.y - (c.y - vh / 2 - zoom.offsetY) * k)
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (zoom.scale > 1.01f) {
                            // As wide as the screen: sideways is the pager's, it turns the page.
                            val wide = size?.let { (w, h) -> ZoomMath.maxOffset(zoom.scale, vw, vh, w, h).first > 1f } ?: false
                            if (wide || abs(total.y) >= abs(total.x)) {
                                zoom.panBy(pan.x, pan.y)
                                ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                        if (ev.changes.any { (onScreen(it.position) - from).getDistance() > viewConfiguration.touchSlop }) moved = true
                        up = ev.changes.first().uptimeMillis
                    } while (ev.changes.any { it.pressed })
                    if (moved || fingers > 1 || up - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) return@awaitEachGesture
                    val at = down.position
                    if (single?.isActive == true && down.uptimeMillis - tappedAt < viewConfiguration.doubleTapTimeoutMillis) {
                        single?.cancel()
                        single = null
                        toggle(at)
                    } else {
                        tappedAt = up
                        val wait = viewConfiguration.doubleTapTimeoutMillis
                        single = scope.launch {
                            delay(wait)
                            tap(at.x / vw)
                        }
                    }
                }
            }.testTag(if (current) "reader-pdf-page" else "reader-pdf-next"),
        ) {
            val s = sharp?.takeIf { it.scale == zoom.scale && it.x == zoom.offsetX && it.y == zoom.offsetY }
            whole?.let {
                Piece(it, Modifier.graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.offsetX
                    translationY = zoom.offsetY
                }.testTag("reader-pdf-whole"))
            }
            if (s != null) Piece(s, Modifier.testTag("reader-pdf-sharp"))
        }
    }
}

/** [d] at its place in the view, in the view's pixels. */
@Composable
private fun Piece(d: Drawn, modifier: Modifier) {
    // Out of memory it was drawn with half the pixels: then the page is as large, but less sharp.
    val fit = d.cut
    Box(modifier.fillMaxSize()) {
        Image(
            remember(d) { d.bitmap.asImageBitmap() }, contentDescription = null, contentScale = ContentScale.FillBounds,
            modifier = Modifier.layout { m, c ->
                val p = m.measure(Constraints.fixed(fit.v.bitmapW, fit.v.bitmapH))
                layout(c.maxWidth, c.maxHeight) { p.place(fit.left, fit.top) }
            }.background(FerryTokens.pdfPage),
        )
    }
}
