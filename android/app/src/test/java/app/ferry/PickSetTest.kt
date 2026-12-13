package app.ferry

import app.ferry.ui.phone.send.PickSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Design §3.2 / plan §2.3: the picks are kept in library order (newest first = grid order), whatever the pick order. */
class PickSetTest {
    // Library order: ids 9, 7, 5, 2 (newest first).
    private val rank = mapOf(9L to 0, 7L to 1, 5L to 2, 2L to 3)

    @Test fun picksAreInLibraryOrder() {
        var sel: Set<Long> = emptySet()
        sel = PickSet.toggle(sel, 2, single = false, rank = rank)
        sel = PickSet.toggle(sel, 9, single = false, rank = rank)
        sel = PickSet.toggle(sel, 5, single = false, rank = rank)
        assertEquals(listOf(9L, 5L, 2L), sel.toList())
        sel = PickSet.toggle(sel, 5, single = false, rank = rank)
        assertEquals(listOf(9L, 2L), sel.toList())
    }

    @Test fun dayAndAlbumSelectAllAndClear() {
        var sel: Set<Long> = linkedSetOf(2L)
        sel = PickSet.addAll(sel, listOf(5L, 9L), rank)
        assertEquals(listOf(9L, 5L, 2L), sel.toList())
        sel = PickSet.removeAll(sel, listOf(9L, 2L), rank)
        assertEquals(listOf(5L), sel.toList())
        assertEquals(2, PickSet.changed(setOf(5L, 9L), setOf(5L, 7L)))
    }

    @Test fun pruneDropsGoneIds() {
        assertEquals(listOf(7L, 2L), PickSet.prune(linkedSetOf(2L, 42L, 7L), rank).toList())
    }

    @Test fun singleModeKeepsOne() {
        var sel = PickSet.toggle(emptySet(), 9, single = true, rank = rank)
        sel = PickSet.toggle(sel, 7, single = true, rank = rank)
        assertEquals(setOf(7L), sel)
        assertTrue(PickSet.toggle(sel, 7, single = true, rank = rank).isEmpty())
    }
}
