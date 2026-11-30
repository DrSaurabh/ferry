package app.ferry.ui.phone.controller

import kotlin.math.abs

/**
 * The controller's touch pad, as pure rules (design §2, M20, M25-C5; `PadGesturesTest`):
 * - a tap in the thin outer **edge band** (40 dp, at most 20 % of the pad's smaller side) sends that edge's arrow;
 *   a tap anywhere else is **OK**;
 * - a swipe of ≥ 32 dp sends one arrow by its larger axis; holding after the swipe repeats it every 300 ms;
 * - when the TV's picture is zoomed (`zoom.level > 1`) a one-finger drag **pans** instead (fractions of the pad);
 * - a pinch zooms one step in / out each time the finger distance grows / shrinks by 25 %.
 */
object PadGestures {
    const val BAND_DP = 40f
    const val SWIPE_DP = 32f
    const val REPEAT_MS = 300L
    const val PINCH_IN = 1.25f
    const val PINCH_OUT = 0.8f

    /** The band width in px for a pad of [w]×[h] px at [density] px per dp. */
    fun bandPx(w: Float, h: Float, density: Float): Float = minOf(BAND_DP * density, minOf(w, h) * 0.2f)

    /** A tap at ([x], [y]) on a [w]×[h] pad: "up" / "down" / "left" / "right" in the band (nearest edge), else "ok". */
    fun tap(x: Float, y: Float, w: Float, h: Float, band: Float): String {
        val d = listOf("left" to x, "right" to w - x, "up" to y, "down" to h - y).minByOrNull { it.second }!!
        return if (d.second <= band) d.first else "ok"
    }

    /** A finished swipe of ([dx], [dy]) px: the arrow by the larger axis, or null when shorter than [minPx]. */
    fun swipe(dx: Float, dy: Float, minPx: Float): String? {
        if (maxOf(abs(dx), abs(dy)) < minPx) return null
        return if (abs(dx) >= abs(dy)) (if (dx > 0) "right" else "left") else (if (dy > 0) "down" else "up")
    }

    /** Dragging pans only while the TV's picture is zoomed in (M20). */
    fun pans(zoomLevel: Double): Boolean = zoomLevel > 1.0

    /** A drag of ([dx], [dy]) px on a [w]×[h] pad as `pan_dx`/`pan_dy` (fractions, −1…1). */
    fun pan(dx: Float, dy: Float, w: Float, h: Float): Pair<Double, Double> =
        (dx.toDouble() / w).coerceIn(-1.0, 1.0) to (dy.toDouble() / h).coerceIn(-1.0, 1.0)

    /** Finger distance now / at the last step: "in", "out" or null (no step yet). */
    fun pinch(ratio: Float): String? = when {
        ratio >= PINCH_IN -> "in"
        ratio <= PINCH_OUT -> "out"
        else -> null
    }
}
