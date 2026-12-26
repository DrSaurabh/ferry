package app.ferry.core.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ceil

/** 2.3 Ph55 (D§8.2): the page formulas with the numbers of the proof (`v2.3-03p` 1a, 1b, 1i). */
class PageMathTest {
    /** What a WebView answers for [columns] columns: an old one keeps a column's fraction of a px, a new one rounds it up. */
    private fun range(columns: Int, a: PageMath.Area, old: Boolean): Int {
        val col = if (old) a.cssW * a.density else ceil(a.cssW * a.density - PageMath.EPS)
        return Math.round((columns - 1) * (col + PageMath.GAP * a.density) + col).toInt()
    }

    @Test fun theTextAreaIsWholeCssPixelsRoundedDown() {
        assertEquals(PageMath.Area(720, 404, 1440, 808, 2.0), PageMath.area(1440, 808, 2f))
        val phone = PageMath.area(995, 1837, 2.625f) // the proof's phone: 995 px made pages drift, 994 don't
        assertEquals(379, phone.cssW)
        assertEquals(994, phone.width)
        for (d in listOf(2.46f, 2.55f, 2.625f, 3f, 3.125f, 3.5f, 3.83f)) for (px in 900..1000) {
            val a = PageMath.area(px, px * 2, d)
            assertTrue("$d $px: $a", a.width <= px && px - a.width <= ceil(d) && a.width <= a.cssW * a.density + PageMath.EPS)
        }
    }

    @Test fun everyDensityOfTheProofGivesTheRightPagesOldAndNewWebView() {
        var d = 2.46f
        while (d <= 3.84f) {
            val a = PageMath.area((379 * d).toInt() + 1, (700 * d).toInt() + 1, d)
            for (old in listOf(true, false)) for (columns in listOf(2, 3, 10, 191, 280, 601, 1500, 2661)) {
                val p = PageMath.pages(range(columns, a, old), a)
                assertEquals("density $d old $old", columns - 1, p.count) // the last column is the empty one
                val real = (if (old) a.cssW * a.density else ceil(a.cssW * a.density - PageMath.EPS)) + PageMath.GAP * a.density
                for (page in listOf(0, p.count / 2, p.count - 1)) {
                    // Under 2 px (the range and the area are whole px): the gap between two pages is 48 CSS px.
                    assertTrue("density $d old $old page $page", abs(p.x(page) - page * real) < 2)
                    assertEquals(page, p.at(p.x(page)))
                }
            }
            d += 0.05f
        }
    }

    /** The two margins of 0.001: a density a hair off must neither lose a CSS px nor add one. */
    @Test fun aDensityAHairOffChangesNothing() {
        for (d in listOf(2.625f, 2.55f, 3.125f, 1.3333334f)) for (k in listOf(300, 360, 379, 720)) {
            val px = ceil(k * d.toDouble() - 1e-6).toInt()
            assertEquals("$d × $k", k, PageMath.area(px, px, d).cssW)
        }
        val a = PageMath.Area(360, 640, 1080, 1920, 3.0000001) // new WebView: 1080, not 1081
        assertEquals(700, PageMath.pages(701 * (1080 + 144) - 144, a).count)
    }

    @Test fun lessThanTwoColumnsIsOnePageAndNothingIsDivided() {
        val a = PageMath.area(1440, 808, 2f)
        for (r in listOf(0, 1, 1440, 1441)) {
            val p = PageMath.pages(r, a)
            assertEquals(PageMath.Pages(1, 0.0), p)
            assertEquals(0, p.x(0))
            assertEquals(0, p.at(500))
        }
        assertEquals(1, PageMath.pages(1440 + 1536, a).count) // a chapter of one page and the empty column
    }

    @Test fun aLittleHigherIsNotThePageLimit() {
        assertFalse(PageMath.overLimit(1841, 1837))
        assertTrue(PageMath.overLimit(1837 * 2, 1837))
        assertFalse(PageMath.overLimit(5000, 0))
    }
}
