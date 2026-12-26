package app.ferry.core.reader

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 2.3 Ph55 (D§8.2, proof `v2.3-03p` 1a, 1b): the arithmetic of real pages. The WebView lays a chapter out in columns
 * of exactly the text area's width with [GAP] CSS px between them; a page turn is a horizontal scroll by one step.
 * Pure (`PageMathTest`).
 */
object PageMath {
    /** `column-gap` of the reader's CSS, in CSS px. */
    const val GAP = 48

    /** Density is a float: 360 × 2.625 may come out a hair below the whole number. */
    const val EPS = 0.001

    /** A chapter higher than this many views has run into the page limit of an old WebView. */
    const val LIMIT_VIEWS = 1.5

    /** The text area: a whole number of CSS px ([cssW] × [cssH]), its size in px rounded **down** ([width] × [height]). */
    data class Area(val cssW: Int, val cssH: Int, val width: Int, val height: Int, val density: Double)

    /** The largest text area within [availW] × [availH] px. */
    fun area(availW: Int, availH: Int, density: Float): Area {
        val d = density.toDouble()
        val w = css(availW, d)
        val h = css(availH, d)
        return Area(w, h, floor(w * d + EPS).toInt(), floor(h * d + EPS).toInt(), d)
    }

    private fun css(px: Int, d: Double) = floor(px / d + EPS).toInt().coerceAtLeast(1)

    /** [count] pages, [step] px apart (0 = one page, nothing to turn). */
    data class Pages(val count: Int, val step: Double) {
        /** Where page [page] (from 0) starts, in px. */
        fun x(page: Int): Int = (page * step).roundToInt()

        /** The page a jump of the WebView's own has landed on. */
        fun at(x: Int): Int = if (step <= 0) 0 else (x / step).roundToInt().coerceIn(0, count - 1)
    }

    /**
     * The pages in a horizontal scroll range of [range] px. Old WebViews lay columns out at a fraction of a px, new ones
     * (83+) round the column up to a whole one: the width that divides the range with the smaller rest is the right one.
     * The last column is the empty one the CSS adds (WebView 83 leaves the last column of long chapters blank): it is
     * never counted.
     */
    fun pages(range: Int, a: Area): Pages {
        val turnable = (range - a.width).toDouble()
        val columns = listOf((a.cssW + GAP) * a.density, ceil(a.cssW * a.density - EPS) + GAP * a.density)
            .map { step -> val n = Math.round(turnable / step); abs(turnable - n * step) to n.toInt() + 1 }
            .minByOrNull { it.first }!!.second
        if (columns < 2) return Pages(1, 0.0)
        return Pages(columns - 1, turnable / (columns - 1))
    }

    fun overLimit(contentPx: Int, viewPx: Int): Boolean = viewPx > 0 && contentPx > LIMIT_VIEWS * viewPx

    /**
     * The place page [page] stands for (0–1): the first page is the start, any other its middle, so another text size
     * and back again leads to the same page.
     */
    fun place(page: Int, count: Int): Float = if (page <= 0 || count <= 1) 0f else (page + 0.5f) / count

    fun pageOf(place: Float, count: Int): Int = floor(place * count).toInt().coerceIn(0, (count - 1).coerceAtLeast(0))

    /** What is kept: as [place], but the last page is the end (1), so a finished document counts as finished. */
    fun kept(page: Int, count: Int, lastPart: Boolean): Float = when {
        count <= 1 -> if (lastPart) 1f else 0f
        page >= count - 1 -> 1f
        else -> place(page, count)
    }

    /** "Go to" [percent] of a document of [parts] parts: the part and the place in it. */
    fun goTo(percent: Int, parts: Int): Pair<Int, Float> {
        val at = percent.coerceIn(0, 100) / 100.0 * parts
        val part = floor(at).toInt().coerceIn(0, (parts - 1).coerceAtLeast(0))
        return part to (at - part).coerceIn(0.0, 1.0).toFloat()
    }
}

/** The reader's text sizes in percent (D§8.2); a size from an older Ferry or a slider goes to the nearest. */
object TextSizes {
    val STEPS = listOf(80, 100, 120, 140, 160, 180, 200)

    /** In the middle between two: the larger one. */
    fun nearest(percent: Int): Int = STEPS.reversed().minByOrNull { abs(it - percent) }!!
    fun larger(percent: Int): Int = STEPS.firstOrNull { it > percent } ?: STEPS.last()
    fun smaller(percent: Int): Int = STEPS.lastOrNull { it < percent } ?: STEPS.first()
}
