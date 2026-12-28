package app.ferry.ui.reader

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Ph17b (design M3): where one PDF page goes in the one viewport bitmap. The page (in PDF points) is drawn "fit" at
 * zoom 1 and scaled by `scale` around the view's centre moved by `offsetX/Y` (view pixels, as `ZoomState`). The
 * bitmap is the view's size, shrunk to fit [MAX_W]×[MAX_H] (memory cap on the stick); the render matrix maps page
 * points to bitmap pixels. Pure (`PdfViewportMathTest`).
 */
object PdfViewportMath {
    const val MAX_W = 1920
    const val MAX_H = 1080

    /** Bitmap size and the page → bitmap matrix (scale [s], translation [tx], [ty]); the bitmap is drawn stretched to the view. */
    data class Viewport(val bitmapW: Int, val bitmapH: Int, val s: Float, val tx: Float, val ty: Float) {
        /** The same picture with half the pixels each way (2.3: out of memory). */
        fun half() = Viewport((bitmapW / 2).coerceAtLeast(1), (bitmapH / 2).coerceAtLeast(1), s / 2, tx / 2, ty / 2)
    }

    /** 2.3 Ph56 (D§8.3) "Full width": the zoom at which the page is as wide as the view (1–4×). */
    fun fullWidth(viewW: Float, viewH: Float, pageW: Float, pageH: Float): Float {
        val pw = pageW.coerceAtLeast(1f)
        val fit = minOf(viewW / pw, viewH / pageH.coerceAtLeast(1f))
        return app.ferry.ui.common.ZoomMath.clampScale(viewW / (pw * fit))
    }

    /** 2.3 Ph57: the part of the page that is on show, as a picture of its own: [left], [top] in the view, [v] draws it. */
    data class Cut(val left: Int, val top: Int, val v: Viewport)

    /**
     * The phone draws in the screen's own pixels and only where the page is, so the letters are sharp and the margins stay
     * dark: never more pixels than the view has. Offsets as in [viewport].
     */
    fun cut(viewW: Float, viewH: Float, pageW: Float, pageH: Float, scale: Float, offsetX: Float, offsetY: Float): Cut {
        val pw = pageW.coerceAtLeast(1f)
        val ph = pageH.coerceAtLeast(1f)
        val s = minOf(viewW / pw, viewH / ph) * scale
        val l = viewW / 2f + offsetX - pw * s / 2f
        val t = viewH / 2f + offsetY - ph * s / 2f
        val left = floor(l + 0.01f).toInt().coerceAtLeast(0)
        val top = floor(t + 0.01f).toInt().coerceAtLeast(0)
        val right = ceil(l + pw * s - 0.01f).toInt().coerceAtMost(viewW.toInt())
        val bottom = ceil(t + ph * s - 0.01f).toInt().coerceAtMost(viewH.toInt())
        return Cut(left, top, Viewport((right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1), s, l - left, t - top))
    }

    fun viewport(viewW: Float, viewH: Float, pageW: Float, pageH: Float, scale: Float, offsetX: Float, offsetY: Float): Viewport {
        val vw = viewW.coerceAtLeast(1f)
        val vh = viewH.coerceAtLeast(1f)
        val k = minOf(1f, MAX_W / vw, MAX_H / vh) // view pixels → bitmap pixels
        val bw = (vw * k).toInt().coerceIn(1, MAX_W)
        val bh = (vh * k).toInt().coerceIn(1, MAX_H)
        val pw = pageW.coerceAtLeast(1f)
        val ph = pageH.coerceAtLeast(1f)
        val fit = minOf(vw / pw, vh / ph)
        val s = fit * scale * k
        val tx = (vw / 2f + offsetX) * k - pw * s / 2f
        val ty = (vh / 2f + offsetY) * k - ph * s / 2f
        return Viewport(bw, bh, s, tx, ty)
    }
}
