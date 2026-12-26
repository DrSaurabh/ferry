package app.ferry.ui.reader

import android.graphics.Bitmap

/**
 * 2.3 Ph56 (D§8.3): the pictures of a PDF's pages for one screen. The next page is drawn after the one on show, so a page
 * turn only swaps two bitmaps. Out of memory: once at half the size, then the caller says it can't be shown. One thread
 * at a time (the renderer has its own lock).
 */
class PdfPages(private val r: PdfPageRenderer) {
    private class Prepared(val page: Int, val v: PdfViewportMath.Viewport, val bitmap: Bitmap)
    @Volatile private var prepared: Prepared? = null

    val count: Int get() = r.pageCount
    fun size(page: Int): Pair<Float, Float> = r.pageSize(page)

    /** Page [page] drawn for [v]; throws [OutOfMemoryError] when there is no room even for half of it. */
    fun draw(page: Int, v: PdfViewportMath.Viewport): Bitmap {
        prepared?.takeIf { it.page == page && it.v == v }?.let { return it.bitmap }
        prepared = null
        return try {
            r.render(page, v)
        } catch (e: OutOfMemoryError) {
            r.render(page, v.half())
        }
    }

    fun prepare(page: Int, v: PdfViewportMath.Viewport) {
        if (page !in 0 until count || prepared?.let { it.page == page && it.v == v } == true) return
        prepared = null
        prepared = try {
            Prepared(page, v, r.render(page, v))
        } catch (e: OutOfMemoryError) { // then it is drawn when it is needed
            null
        }
    }
}
