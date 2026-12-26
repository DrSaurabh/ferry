package app.ferry.core.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3 Ph55 (D§8.1, 8.2): the kept place = chapter + fraction; "about the same place" after another text size. */
class BookPlaceTest {
    @Test fun anotherTextSizeAndBackIsTheSamePage() {
        for (n in listOf(1, 2, 3, 24, 280)) for (page in 0 until n) {
            val place = PageMath.place(page, n)
            for (other in listOf(n + n / 3 + 1, n * 2, n * 5)) {
                val there = PageMath.pageOf(place, other)
                assertTrue("page $page of $n → $there of $other", there in 0 until other)
                assertEquals("page $page of $n", page, PageMath.pageOf(place, n))
            }
        }
    }

    @Test fun startAndEndStayStartAndEnd() {
        assertEquals(0, PageMath.pageOf(0f, 40))
        assertEquals(39, PageMath.pageOf(1f, 40)) // back over the start of a chapter: the last page of the one before
        assertEquals(0f, PageMath.place(0, 40))
        assertEquals(0f, PageMath.kept(0, 40, lastPart = true))
        assertEquals(1f, PageMath.kept(39, 40, lastPart = true)) // finished: leaves the Continue row
    }

    @Test fun whatIsKeptOpensTheSamePageAgain() {
        for (n in listOf(2, 7, 300)) for (page in 0 until n) for (last in listOf(true, false)) {
            assertEquals("$page of $n", page, PageMath.pageOf(PageMath.kept(page, n, last), n))
        }
        assertEquals(0f, PageMath.kept(0, 1, lastPart = false)) // a cover is no progress
        assertEquals(1f, PageMath.kept(0, 1, lastPart = true))
    }

    @Test fun placesOf22StayWhereTheyWere() {
        // 2.2 kept scrollY / range: any value from 0 to 1.
        for (f in listOf(0f, 0.013f, 0.5f, 0.98f, 1f)) assertTrue(PageMath.pageOf(f, 24) in 0..23)
        assertEquals(12, PageMath.pageOf(0.5f, 24))
    }

    @Test fun goToCoversTheWholeDocument() {
        assertEquals(0 to 0f, PageMath.goTo(0, 21))
        assertEquals(20 to 1f, PageMath.goTo(100, 21))
        assertEquals(10 to 0.5f, PageMath.goTo(50, 21))
        assertEquals(0 to 0.34f, PageMath.goTo(34, 1))
        for (p in 0..100) assertTrue(PageMath.goTo(p, 7).let { it.first in 0..6 && it.second in 0f..1f })
    }

    @Test fun oldTextSizesGoToTheNearestStep() {
        assertEquals(listOf(80, 100, 120, 140, 160, 180, 200), TextSizes.STEPS)
        assertEquals(80, TextSizes.nearest(10))
        assertEquals(100, TextSizes.nearest(100))
        assertEquals(120, TextSizes.nearest(110))
        assertEquals(140, TextSizes.nearest(130))
        assertEquals(120, TextSizes.nearest(129))
        assertEquals(200, TextSizes.nearest(900))
        assertEquals(120, TextSizes.larger(100))
        assertEquals(200, TextSizes.larger(200))
        assertEquals(80, TextSizes.smaller(80))
        assertEquals(180, TextSizes.smaller(200))
    }
}
