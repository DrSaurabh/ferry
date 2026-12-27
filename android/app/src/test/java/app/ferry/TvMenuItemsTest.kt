package app.ferry

import app.ferry.ui.tv.TvMenuItem
import app.ferry.ui.tv.TvMenuItems
import app.ferry.ui.tv.TvMenuKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Ph17a, Ph19 (M22 exactly, About included since Ph19 — CP145 [E5]): the TV Menu's items per screen, Zoom first. */
class TvMenuItemsTest {
    private fun ids(k: TvMenuKind) = TvMenuItems.forScreen(k).map { it.id }

    @Test fun itemsPerScreen() {
        // Ph29a (M228, R23, R24): Frame by frame, Speed, Loop set start / set end / clear on the video player.
        assertEquals(listOf("zoom", "frame", "play_speed", "loop_start", "loop_end", "loop_clear", "wrong", "about"), ids(TvMenuKind.VIDEO))
        assertEquals(listOf("zoom", "speed", "shuffle", "date", "wrong", "about"), ids(TvMenuKind.PHOTOS))
        assertEquals(listOf("zoom", "wrong", "about"), ids(TvMenuKind.PDF))
        assertEquals(listOf("text_size", "wrong", "about"), ids(TvMenuKind.TEXT)) // 2.3 Ph56: text has pages
        assertEquals(listOf("wrong", "about", "standby", "name"), ids(TvMenuKind.HOME)) // Ph29c (M243, B366)
        assertEquals(listOf("wrong", "about"), ids(TvMenuKind.CAST))
        assertEquals(listOf("wrong", "about", "name"), ids(TvMenuKind.PC_NOT_FOUND)) // 2.3 Ph53: This TV's name
        assertEquals(listOf("sort", "slideshow", "wrong", "about"), ids(TvMenuKind.EXPLORER)) // Ph28a
        assertEquals(listOf("text_size", "chapters", "wrong", "about"), ids(TvMenuKind.BOOK)) // Ph30, 2.3 Ph56
    }

    @Test fun zoomIsFirstWhereverItIs() {
        for (k in TvMenuKind.values()) {
            val items = TvMenuItems.forScreen(k)
            if (TvMenuItem.ZOOM in items) assertEquals(TvMenuItem.ZOOM, items.first())
            // M22: … Feedback, About; Ph29c (B366): the Home menu's TV setting comes after About.
            val core = items - TvMenuItem.STANDBY - TvMenuItem.NAME
            assertEquals(TvMenuItem.ABOUT, core.last())
            assertEquals(TvMenuItem.WRONG, core[core.size - 2])
            if (TvMenuItem.STANDBY in items) assertEquals(listOf(TvMenuItem.STANDBY, TvMenuItem.NAME), items.takeLast(2)) // 2.3 Ph53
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
