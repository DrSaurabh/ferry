package app.ferry

import app.ferry.ui.tv.TvMenuItem
import app.ferry.ui.tv.TvMenuItems
import app.ferry.ui.tv.TvMenuKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Ph17a (M22 minus About, which Ph19 adds — CP145 [E5]): the TV Menu's items per screen, Zoom first. */
class TvMenuItemsTest {
    private fun ids(k: TvMenuKind) = TvMenuItems.forScreen(k).map { it.id }

    @Test fun itemsPerScreen() {
        assertEquals(listOf("zoom", "wrong"), ids(TvMenuKind.VIDEO))
        assertEquals(listOf("zoom", "speed", "shuffle", "date", "wrong"), ids(TvMenuKind.PHOTOS))
        assertEquals(listOf("zoom", "wrong"), ids(TvMenuKind.PDF))
        assertEquals(listOf("wrong"), ids(TvMenuKind.TEXT))
        assertEquals(listOf("wrong"), ids(TvMenuKind.HOME))
        assertEquals(listOf("wrong"), ids(TvMenuKind.CAST))
        assertEquals(listOf("wrong"), ids(TvMenuKind.PC_NOT_FOUND))
    }

    @Test fun zoomIsFirstWhereverItIs() {
        for (k in TvMenuKind.values()) {
            val items = TvMenuItems.forScreen(k)
            if (TvMenuItem.ZOOM in items) assertEquals(TvMenuItem.ZOOM, items.first())
            assertEquals(TvMenuItem.WRONG, items.last())
        }
    }

    @Test fun upDownStopAtTheEnds() {
        assertEquals(1, TvMenuItems.move(0, 5, down = true))
        assertEquals(4, TvMenuItems.move(4, 5, down = true))
        assertEquals(0, TvMenuItems.move(0, 5, down = false))
        assertEquals(2, TvMenuItems.move(3, 5, down = false))
        assertEquals(0, TvMenuItems.move(0, 1, down = true))
    }
}
