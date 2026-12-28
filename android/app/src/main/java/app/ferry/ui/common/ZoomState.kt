package app.ferry.ui.common

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue

/**
 * Zoom and pan arithmetic shared by the phone preview (Ph14, P12) and the TV viewer (Ph17a/b, T7). Pure Kotlin
 * (`ZoomMathTest`). The content is drawn "fit" (whole picture visible) at scale 1; offsets are in view pixels from
 * the centre and are clamped so the picture never leaves an empty gap at an edge.
 */
object ZoomMath {
    /** The steps the TV's Zoom keys walk through. */
    val STEPS = floatArrayOf(1f, 1.5f, 2f, 3f, 4f)
    const val MIN = 1f
    const val MAX = 4f

    fun clampScale(s: Float, max: Float = MAX): Float = s.coerceIn(MIN, max)

    fun stepUp(s: Float): Float = STEPS.firstOrNull { it > s + 0.01f } ?: MAX
    fun stepDown(s: Float): Float = STEPS.lastOrNull { it < s - 0.01f } ?: MIN

    /** Size of the content when fitted into the view (keeps the aspect ratio). */
    fun fitSize(viewW: Float, viewH: Float, contentW: Float, contentH: Float): Pair<Float, Float> {
        if (contentW <= 0f || contentH <= 0f || viewW <= 0f || viewH <= 0f) return viewW to viewH
        val k = minOf(viewW / contentW, viewH / contentH)
        return contentW * k to contentH * k
    }

    /** Largest |offset| on each axis at [scale]: half of how far the scaled picture overhangs the view. */
    fun maxOffset(scale: Float, viewW: Float, viewH: Float, contentW: Float, contentH: Float): Pair<Float, Float> {
        val (fw, fh) = fitSize(viewW, viewH, contentW, contentH)
        return maxOf(0f, (fw * scale - viewW) / 2f) to maxOf(0f, (fh * scale - viewH) / 2f)
    }

    fun clamp(v: Float, limit: Float): Float = v.coerceIn(-limit, limit)
}

/** Compose state over [ZoomMath]: [scale], [offsetX], [offsetY] for a `graphicsLayer`. [max] = the largest zoom (2.3: 5× for a PDF on the phone). */
class ZoomState(private val max: Float = ZoomMath.MAX) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offsetX by mutableFloatStateOf(0f)
        private set
    var offsetY by mutableFloatStateOf(0f)
        private set
    private var viewW = 0f
    private var viewH = 0f
    private var contentW = 0f
    private var contentH = 0f

    fun setSizes(viewW: Float, viewH: Float, contentW: Float, contentH: Float) {
        this.viewW = viewW
        this.viewH = viewH
        this.contentW = contentW
        this.contentH = contentH
        clampOffsets()
    }

    fun fit() {
        scale = 1f
        offsetX = 0f
        offsetY = 0f
    }

    fun zoomBy(factor: Float) {
        scale = ZoomMath.clampScale(scale * factor, max)
        clampOffsets()
    }

    fun zoomTo(s: Float) {
        scale = ZoomMath.clampScale(s, max)
        clampOffsets()
    }

    fun panBy(dx: Float, dy: Float) {
        offsetX += dx
        offsetY += dy
        clampOffsets()
    }

    private fun clampOffsets() {
        val (mx, my) = ZoomMath.maxOffset(scale, viewW, viewH, contentW, contentH)
        offsetX = ZoomMath.clamp(offsetX, mx)
        offsetY = ZoomMath.clamp(offsetY, my)
    }
}
