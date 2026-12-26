package app.ferry.ui.reader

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
