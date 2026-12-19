package app.ferry

import app.ferry.ui.tv.Playlist
import app.ferry.ui.tv.Playlist.Move
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Ph28a (B17): ⏮/⏭ in a TV playlist — move inside the list, nothing at the ends ("First video" / "Last video"). */
class PlaylistTest {
    @Test fun nextMovesUntilTheLast() {
        assertEquals(Move.To(1), Playlist.next(0, 3))
        assertEquals(Move.To(2), Playlist.next(1, 3))
        assertEquals(Move.Last, Playlist.next(2, 3))
    }

    @Test fun singleVideoIsFirstAndLast() {
        assertEquals(Move.Last, Playlist.next(0, 1))
        assertEquals(Move.First, Playlist.prev(0, 0))
    }

    @Test fun prevGoesBackNearTheStartElseRestarts() {
        assertEquals(Move.To(1), Playlist.prev(2, 0))
        assertEquals(Move.To(1), Playlist.prev(2, Playlist.RESTART_MS))
        assertEquals(Move.Restart, Playlist.prev(2, Playlist.RESTART_MS + 1))
        assertEquals(Move.Restart, Playlist.prev(0, 60_000))
        assertEquals(Move.First, Playlist.prev(0, 1_000))
    }

    @Test fun endGoesOnExceptAfterTheLast() {
        assertEquals(1, Playlist.afterEnd(0, 2))
        assertNull(Playlist.afterEnd(1, 2))
    }

    @Test fun startIsClamped() {
        assertEquals(0, Playlist.startIndex(-1, 3))
        assertEquals(2, Playlist.startIndex(7, 3))
        assertEquals(0, Playlist.startIndex(0, 0))
    }
}
