package app.ferry.ui.reader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File

/**
 * Ph17b (design M3): one PDF on the TV. One open page at a time; [render] draws only the viewport into one bitmap
 * (≤ 1920×1080, [PdfViewportMath]) with the zoom / pan matrix, filled white first; only that bitmap is kept (it is
 * reused while its size stays). Not thread-safe: the screen calls it from one thread at a time ([lock]).
 * Opening throws for a broken or password-protected PDF (`IOException` / `SecurityException`).
 */
class PdfPageRenderer(file: File) : AutoCloseable {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try {
        PdfRenderer(fd)
    } catch (e: Exception) {
        fd.close()
        throw e
    }
    val lock = Any()
    val pageCount: Int = renderer.pageCount
    private var page: PdfRenderer.Page? = null
    private var bitmap: Bitmap? = null
    private var closed = false

    /** Page [index]'s size in points (opens it). */
    fun pageSize(index: Int): Pair<Float, Float> = synchronized(lock) {
        val p = open(index)
        p.width.toFloat() to p.height.toFloat()
    }

    private fun open(index: Int): PdfRenderer.Page {
        check(!closed) { "PDF closed" } // CS13: a late render after the screen left (caught by the page's render)
        page?.let {
            if (it.index == index) return it
            page = null // before anything can fail: a page is closed once, and the next one can still be opened (CO304)
            it.close()
        }
        return renderer.openPage(index).also { page = it }
    }

    /** Renders page [index] for [v]; the returned bitmap is replaced by the next call (copy before showing). */
    fun render(index: Int, v: PdfViewportMath.Viewport): Bitmap = synchronized(lock) {
        val p = open(index)
        val b = bitmap?.takeIf { it.width == v.bitmapW && it.height == v.bitmapH }
            ?: Bitmap.createBitmap(v.bitmapW, v.bitmapH, Bitmap.Config.ARGB_8888).also { bitmap?.recycle(); bitmap = it }
        b.eraseColor(Color.WHITE)
        val m = Matrix().apply {
            setScale(v.s, v.s)
            postTranslate(v.tx, v.ty)
        }
        p.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        b.copy(Bitmap.Config.ARGB_8888, false)
    }

    /** Idempotent (CS13: the screen's dispose and the next document may both close it). */
    override fun close() = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        page?.close()
        page = null
        renderer.close()
        fd.close()
        bitmap?.recycle()
        bitmap = null
    }
}

/**
 * CS13 (Ph28b, design §5.6): at most one PDF is open on the TV. The document screen registers the renderer it opened
 * with its owner (the screen); the renderer is closed when that screen leaves ([closeOwned], `onDispose`) **and**
 * before the next document is opened ([closeCurrent]) — never left to the garbage collector. Any thread.
 */
object OpenPdf {
    private var current: PdfPageRenderer? = null
    private var owner: Any? = null

    @Synchronized
    fun set(o: Any, r: PdfPageRenderer) {
        if (current !== r) current?.let { runCatching { it.close() } }
        current = r
        owner = o
    }

    @Synchronized
    fun closeCurrent() {
        current?.let { runCatching { it.close() } }
        current = null
        owner = null
    }

    @Synchronized
    fun closeOwned(o: Any) {
        if (owner === o) closeCurrent()
    }

    /** Tests: is a PDF open now? */
    @Synchronized
    fun isOpen(): Boolean = current != null
}
