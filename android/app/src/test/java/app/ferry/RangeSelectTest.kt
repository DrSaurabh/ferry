package app.ferry

import app.ferry.ui.phone.send.RangeEvent
import app.ferry.ui.phone.send.RangeSelect
import app.ferry.ui.phone.send.RangeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Design §3.2 / M216: long-press + drag ranges (Google Photos rule). Cells 10..17 in grid order. */
class RangeSelectTest {
    private val cells = (10L..17L).toList()
    private val rank = cells.withIndex().associate { (i, id) -> id to i }

    private fun drag(base: Set<Long>, start: Int, vararg moves: Int): Set<Long> {
        var s: RangeState? = RangeSelect.reduce(null, RangeEvent.Start(cells, base, start))
        for (m in moves) s = RangeSelect.reduce(s, RangeEvent.Move(m))
        return RangeSelect.picks(s!!, rank)
    }

    @Test fun longPressAloneTogglesTheStartItem() {
        assertEquals(listOf(12L), drag(emptySet(), 2).toList())
        assertEquals(listOf(11L), drag(setOf(11L, 12L), 2).toList())
    }

    @Test fun startUnselectedSelectsTheRange() {
        assertEquals(listOf(12L, 13L, 14L, 15L), drag(emptySet(), 2, 3, 5).toList())
        // Backwards too, and earlier picks stay.
        assertEquals(listOf(10L, 11L, 12L, 17L), drag(setOf(17L), 2, 1, 0).toList())
    }

    @Test fun startSelectedUnselectsTheRange() {
        val base = cells.toSet()
        assertEquals(listOf(10L, 11L, 15L, 16L, 17L), drag(base, 2, 4).toList())
    }

    @Test fun movingBackRestoresWhatWasThere() {
        // 14 was picked before the drag; the range passes over it and comes back: it stays picked, 15/16 drop out.
        assertEquals(listOf(12L, 13L, 14L), drag(setOf(14L), 2, 6, 3).toList())
        // Start selected (14): the range unselects 14..16; coming back to 14 gives 15 and 16 back.
        assertEquals(listOf(15L, 16L), drag(setOf(14L, 15L, 16L), 4, 6, 4).toList())
    }

    @Test fun outsideIndicesAreIgnored() {
        assertNull(RangeSelect.reduce(null, RangeEvent.Move(3)))
        assertNull(RangeSelect.reduce(null, RangeEvent.Start(cells, emptySet(), 99)))
        assertEquals(listOf(12L, 13L), drag(emptySet(), 2, 3, -1, 42).toList())
    }

    @Test fun singleModePicksTheItemUnderTheFinger() {
        var s = RangeSelect.reduce(null, RangeEvent.Start(cells, emptySet(), 1))
        s = RangeSelect.reduce(s, RangeEvent.Move(4))
        assertEquals(setOf(14L), RangeSelect.picks(s!!, rank, single = true))
    }
}
