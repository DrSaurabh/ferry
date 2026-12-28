package app.ferry

import app.ferry.ui.reader.PdfViewportMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ph17b (design M3, T8): the PDF page's render matrix for zoom / pan, the bitmap ≤ 1920×1080. */
class PdfViewportMathTest {
    private val eps = 0.01f

    @Test fun fitA4PortraitOn1080p() {
        // A4 = 595×842 pt on a 1920×1080 view: fit by height, centred horizontally.
        val v = PdfViewportMath.viewport(1920f, 1080f, 595f, 842f, 1f, 0f, 0f)
        assertEquals(1920, v.bitmapW)
        assertEquals(1080, v.bitmapH)
        assertEquals(1080f / 842f, v.s, eps)
        assertEquals(0f, v.ty, eps)
        assertEquals((1920f - 595f * v.s) / 2f, v.tx, eps)
    }

    @Test fun fullWidthIsAsWideAsTheView() { // 2.3 Ph56 (D§8.3)
        val s = PdfViewportMath.fullWidth(1920f, 1080f, 595f, 842f)
        assertEquals(1920f / (595f * 1080f / 842f), s, eps)
        val top = app.ferry.ui.common.ZoomMath.maxOffset(s, 1920f, 1080f, 595f, 842f).second
        val v = PdfViewportMath.viewport(1920f, 1080f, 595f, 842f, s, 0f, top)
        assertEquals("from the left edge", 0f, v.tx, 0.5f)
        assertEquals("from the top edge", 0f, v.ty, 0.5f)
        assertEquals("to the right edge", 1920f, 595f * v.s, 0.5f)
        assertEquals("a wide page is whole already", 1f, PdfViewportMath.fullWidth(1920f, 1080f, 1600f, 900f), eps)
        assertEquals("never more than the largest zoom", 4f, PdfViewportMath.fullWidth(1920f, 1080f, 100f, 2000f), eps)
        val h = v.half()
        assertEquals(960, h.bitmapW)
        assertEquals("the same picture", v.s / 2, h.s, eps)
    }

    @Test fun thePhoneDrawsOnlyWhereThePageIs() { // 2.3 Ph57
        val c = PdfViewportMath.cut(1080f, 2200f, 595f, 842f, 1f, 0f, 0f)
        assertEquals(1080, c.v.bitmapW)
        assertEquals(1529f, c.v.bitmapH.toFloat(), 1f)
        assertEquals("in the middle", (2200 - 1528) / 2f, c.top.toFloat(), 1f)
        assertEquals(0, c.left)
        assertEquals("the page's top left corner is the picture's", 0f, c.v.ty, 1f)
        val z = PdfViewportMath.cut(1080f, 2200f, 595f, 842f, 2.5f, 300f, -500f)
        assertEquals("never more than the view", listOf(1080, 2200), listOf(z.v.bitmapW, z.v.bitmapH))
        assertEquals(1080f / 595f * 2.5f, z.v.s, eps)
        assertEquals(540f + 300f, z.v.tx + 595f * z.v.s / 2f + z.left, eps)
        assertEquals(1100f - 500f, z.v.ty + 842f * z.v.s / 2f + z.top, eps)
    }

    @Test fun bitmapCappedOn4kView() {
        val v = PdfViewportMath.viewport(3840f, 2160f, 595f, 842f, 1f, 0f, 0f)
        assertEquals(1920, v.bitmapW)
        assertEquals(1080, v.bitmapH)
        assertEquals(1080f / 842f, v.s, eps) // same picture, half the pixels of the view
    }

    @Test fun zoomTwiceDoublesScaleAroundTheCentre() {
        val fit = PdfViewportMath.viewport(1920f, 1080f, 595f, 842f, 1f, 0f, 0f)
        val z = PdfViewportMath.viewport(1920f, 1080f, 595f, 842f, 2f, 0f, 0f)
        assertEquals(fit.s * 2f, z.s, eps)
        // The page centre stays at the view centre.
        assertEquals(960f, z.tx + 595f * z.s / 2f, eps)
        assertEquals(540f, z.ty + 842f * z.s / 2f, eps)
        assertTrue("page taller than the view", 842f * z.s > 1080f)
    }

    @Test fun panMovesThePage() {
        val z = PdfViewportMath.viewport(1920f, 1080f, 595f, 842f, 2f, 0f, 0f)
        val p = PdfViewportMath.viewport(1920f, 1080f, 595f, 842f, 2f, 100f, -200f)
        assertEquals(z.tx + 100f, p.tx, eps)
        assertEquals(z.ty - 200f, p.ty, eps)
    }

    @Test fun smallViewIsNotScaledUp() {
        val v = PdfViewportMath.viewport(960f, 540f, 612f, 792f, 1f, 0f, 0f)
        assertEquals(960, v.bitmapW)
        assertEquals(540, v.bitmapH)
        assertEquals(540f / 792f, v.s, eps)
    }
}
