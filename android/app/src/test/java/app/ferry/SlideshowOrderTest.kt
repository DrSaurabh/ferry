package app.ferry

import app.ferry.ui.tv.SlideshowOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.random.Random

/** Ph17b (T10): the slideshow's order — in order, or shuffled without repeats until all photos were shown. */
class SlideshowOrderTest {
    @Test fun inOrderWraps() {
        val o = SlideshowOrder(3)
        assertEquals(1, o.next(0, shuffle = false))
        assertEquals(2, o.next(1, shuffle = false))
        assertEquals(0, o.next(2, shuffle = false))
    }

    @Test fun shuffleShowsEveryPhotoOnceBeforeRepeating() {
        for (seed in 1..50) {
            val n = 7
            val o = SlideshowOrder(n, Random(seed))
            var cur = seed % n
            o.newRound(cur)
            repeat(5) { // five windows of n photos: the one on screen + the next n−1 are all different
                val seen = mutableListOf(cur)
                repeat(n - 1) {
                    val nx = o.next(cur, shuffle = true)
                    assertNotEquals("no photo twice in a row", cur, nx)
                    cur = nx
                    seen += cur
                }
                assertEquals("window $seen", (0 until n).toSet(), seen.toSet())
            }
        }
    }

    @Test fun shuffleIsNotJustInOrder() {
        val o = SlideshowOrder(10, Random(42))
        o.newRound(0)
        var cur = 0
        val walk = (1..9).map { cur = o.next(cur, shuffle = true); cur }
        assertNotEquals((1..9).toList(), walk)
    }

    @Test fun onePhoto() {
        val o = SlideshowOrder(1)
        assertEquals(0, o.next(0, shuffle = true))
        assertEquals(0, o.next(0, shuffle = false))
    }
}
