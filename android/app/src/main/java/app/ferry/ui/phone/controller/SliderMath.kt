package app.ferry.ui.phone.controller

import app.ferry.core.cast.ControlV3
import app.ferry.core.reader.TextSizes
import kotlin.math.abs
import kotlin.math.roundToInt

/** Which value the one Zoom | Volume slider changes (design §5.2.2, R21, B18). */
enum class SliderMode { Zoom, Volume }

/**
 * The Zoom | Volume slider as pure rules (design §5.2.2, M229; `SliderMathTest`):
 * - the slider's position is a fraction 0…1 of the range (zoom: the TV's `zoom.min…max`, default 1–4×; volume: the
 *   stick's steps 0…`max`);
 * - volume **snaps** to whole steps; zoom is continuous (two decimals);
 * - − / + and a **tap on the track** move exactly **one step** toward the tap (volume: 1 step, zoom: ×1.25) — only
 *   dragging the thumb moves freely (M229);
 * - a pinch on the pad scales the level it started from (continuous, `PinchZoomTest`).
 */
object SliderMath {
    const val ZOOM_STEP = 1.25

    /** Zoom range of the TV's screen; null min/max (older TV) = 1–4× `view`. */
    fun zoomRange(min: Double?, max: Double?, kind: String?): ClosedFloatingPointRange<Double> {
        val text = kind == ControlV3.ZOOM_KIND_TEXT
        val lo = min ?: if (text) ControlV3.ZOOM_TEXT_MIN else ControlV3.ZOOM_VIEW_MIN
        val hi = max ?: if (text) ControlV3.ZOOM_TEXT_MAX else ControlV3.ZOOM_VIEW_MAX
        return lo..maxOf(lo, hi)
    }

    fun fraction(value: Double, range: ClosedFloatingPointRange<Double>): Float {
        val span = range.endInclusive - range.start
        if (span <= 0.0) return 0f
        return ((value - range.start) / span).coerceIn(0.0, 1.0).toFloat()
    }

    /** Zoom level at slider fraction [f] (rounded to 0.01, so "2.3×" is what is sent); [text] = the reader's sizes only. */
    fun zoomAt(f: Float, range: ClosedFloatingPointRange<Double>, text: Boolean = false): Double {
        val v = range.start + f.coerceIn(0f, 1f) * (range.endInclusive - range.start)
        if (text) return TextSizes.nearest((v * 100).roundToInt()) / 100.0
        return (v * 100).roundToInt() / 100.0
    }

    /** Volume step at slider fraction [f]: snapped to the nearest whole step 0…[max]. */
    fun volumeAt(f: Float, max: Int): Int = (f.coerceIn(0f, 1f) * max).roundToInt().coerceIn(0, maxOf(0, max))

    /** − (dir −1) / + (dir 1): one zoom step (×1.25), clamped to [range]; [text] = the reader's next size (2.3 D§8.6). */
    fun zoomNudge(level: Double, dir: Int, range: ClosedFloatingPointRange<Double>, text: Boolean = false): Double {
        if (text) return (level * 100).roundToInt().let { if (dir > 0) TextSizes.larger(it) else TextSizes.smaller(it) } / 100.0
        val v = if (dir > 0) level * ZOOM_STEP else level / ZOOM_STEP
        return ((v.coerceIn(range.start, range.endInclusive)) * 100).roundToInt() / 100.0
    }

    fun volumeNudge(level: Int, dir: Int, max: Int): Int = (level + dir.coerceIn(-1, 1)).coerceIn(0, maxOf(0, max))

    /** M229: a tap at fraction [tapF] on the track moves one step toward the tap (no jump); on the thumb: nothing. */
    fun tapDir(currentF: Float, tapF: Float, thumbHalfF: Float): Int = when {
        abs(tapF - currentF) <= thumbHalfF -> 0
        tapF > currentF -> 1
        else -> -1
    }

    /** Pinch: the level the gesture started from times the finger-distance ratio, clamped (continuous zoom). */
    fun pinchLevel(startLevel: Double, ratio: Float, range: ClosedFloatingPointRange<Double>): Double {
        if (ratio <= 0f) return startLevel
        return ((startLevel * ratio).coerceIn(range.start, range.endInclusive) * 100).roundToInt() / 100.0
    }

    /** "2.3" for the label "Zoom 2.3×"; "130" for "Text size 130 %". */
    fun zoomText(level: Double): String = String.format(java.util.Locale.ROOT, "%.1f", level)
    fun percentText(level: Double): String = (level * 100).roundToInt().toString()
}
