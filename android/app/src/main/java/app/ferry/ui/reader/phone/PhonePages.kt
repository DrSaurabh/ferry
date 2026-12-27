package app.ferry.ui.reader.phone

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.ferry.core.reader.PageMath
import app.ferry.ui.reader.PagedReader
import app.ferry.ui.reader.PagedWebView
import app.ferry.ui.theme.FerryTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The text on the phone: at most this wide, this far from the edges. */
private val TEXT_WIDTH = 720.dp
private val MARGIN = 24.dp
private val TOP = 16.dp

/** So long after the finger came down the WebView knows whether there is a link under it. */
private const val LINK_MS = 90L

/** Longer than this is no tap. */
private const val HOLD_MS = 600L

/** What a drag does when the finger leaves: a fifth of the page (a PDF's, too), or a quick one. */
internal const val FAR = 0.2f
private val QUICK = 400.dp

/**
 * 2.3 Ph57 (design §8.7): the pages of a book or a text on the phone. The WebView is exactly the text area
 * ([PagedReader.attach]); when the phone is turned another one of the new size takes its place and the reader goes on at the
 * same place. The WebView never gets a finger itself (it would scroll the columns): this layer over it turns the pages and
 * hands it a tap only where a link is.
 */
@Composable
fun PhonePages(r: PagedReader, spoken: Modifier, onTap: (Float) -> Unit, onSwipe: () -> Unit) {
    val density = LocalDensity.current.density
    val tap by rememberUpdatedState(onTap)
    val swipe by rememberUpdatedState(onSwipe)
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val full = constraints.maxWidth
        val high = constraints.maxHeight
        val area = remember(full, high) {
            val w = minOf(TEXT_WIDTH.value * density, full - 2 * MARGIN.value * density)
            PageMath.area(w.roundToInt(), (high - TOP.value * density).roundToInt(), density)
        }
        val left = (full - area.width) / 2
        val top = (TOP.value * density).roundToInt()
        key(area) {
            // Exactly these px: a dp size would be rounded once more.
            val exact = Modifier.layout { m, _ ->
                val p = m.measure(Constraints.fixed(area.width, area.height))
                layout(full, high) { p.place(left, top) }
            }
            AndroidView(
                factory = { c ->
                    try {
                        PagedWebView(c).also {
                            it.isHapticFeedbackEnabled = false
                            it.setOnLongClickListener { true } // no selecting: the marks would lie across two pages
                            r.attach(it, area)
                        }
                    } catch (e: Exception) { // the phone has no WebView, or it is being updated just now
                        View(c).also { v -> v.post { r.noWebView(e) } }
                    }
                },
                onRelease = { v -> if (v is PagedWebView) r.detach(v) },
                modifier = exact.testTag("reader-web"),
            )
            if (!r.ready) Box(exact.background(FerryTokens.background).testTag("reader-cover"))
        }
        Box(
            Modifier.align(Alignment.Center).fillMaxSize().then(spoken).pointerInput(r, area) {
                val quick = QUICK.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val t0 = SystemClock.uptimeMillis()
                    val web = r.web
                    fun tell(action: Int, at: Offset) {
                        if (web == null || web !== r.web) return
                        val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, at.x - left, at.y - top, 0)
                        e.source = InputDevice.SOURCE_TOUCHSCREEN
                        web.dispatchTouchEvent(e)
                        e.recycle()
                    }
                    if (r.ready) tell(MotionEvent.ACTION_DOWN, down.position)
                    val speed = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    var sideways: Boolean? = null // null = the finger hasn't moved yet
                    var fingers = 1
                    var last = down.position
                    var lifted = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        fingers = maxOf(fingers, ev.changes.count { it.pressed })
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        speed.addPosition(c.uptimeMillis, c.position)
                        last = c.position
                        val d = last - down.position
                        if (sideways == null && d.getDistance() > viewConfiguration.touchSlop) {
                            sideways = abs(d.x) > abs(d.y)
                            tell(MotionEvent.ACTION_CANCEL, last)
                            swipe()
                        }
                        if (sideways == true) r.drag(d.x) else if (sideways == false) r.scrollBy(-c.positionChange().y)
                        c.consume()
                        if (!c.pressed) {
                            lifted = true
                            break
                        }
                    }
                    val dx = last.x - down.position.x
                    val v = speed.calculateVelocity().x
                    when {
                        sideways == true -> r.drop(
                            when {
                                !lifted -> 0
                                dx < 0 && (-dx > full * FAR || v < -quick) && v < quick -> 1
                                dx > 0 && (dx > full * FAR || v > quick) && v > -quick -> -1
                                else -> 0
                            },
                            "swipe",
                        )
                        sideways == false -> if (r.scrolled) r.save("scroll")
                        !lifted || fingers > 1 || SystemClock.uptimeMillis() - t0 > HOLD_MS -> tell(MotionEvent.ACTION_CANCEL, last)
                        else -> scope.launch {
                            delay((t0 + LINK_MS - SystemClock.uptimeMillis()).coerceAtLeast(0))
                            val link = web != null && web === r.web && r.ready && onLink(web)
                            tell(if (link) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL, last)
                            if (!link) tap(down.position.x / full)
                        }
                    }
                }
            }.testTag("reader-page"),
        )
    }
}

private fun onLink(w: PagedWebView): Boolean = w.hitTestResult.type.let { it == WebView.HitTestResult.SRC_ANCHOR_TYPE || it == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE }
