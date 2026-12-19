package app.ferry.ui.tv

/**
 * Ph28a (B17, design §5.6): every TV video has a playlist — the cast's list, or the videos of the outbox row (later:
 * the explorer folder) it was started from, in that list's order. ⏮/⏭ (remote media keys, the phone's buttons) move
 * in it; at the ends nothing changes and the player shows "First video" / "Last video". Previous more than
 * [RESTART_MS] into a video starts it again (the 2.0 cast rule). Pure (`PlaylistTest`).
 */
data class PlayItem(val name: String, val url: String, val resumeKey: String? = null)

object Playlist {
    const val RESTART_MS = 3_000L

    sealed interface Move {
        /** Play the item at [index]. */
        data class To(val index: Int) : Move
        /** Same video from 0:00. */
        object Restart : Move
        /** Already the first: nothing changes, badge "First video". */
        object First : Move
        /** Already the last: nothing changes, badge "Last video". */
        object Last : Move
    }

    fun next(index: Int, count: Int): Move = if (index < count - 1) Move.To(index + 1) else Move.Last

    fun prev(index: Int, positionMs: Long): Move = when {
        positionMs > RESTART_MS -> Move.Restart
        index > 0 -> Move.To(index - 1)
        else -> Move.First
    }

    /** A finished video goes on with the next one; the last one stays at its end (2.0 cast rule). */
    fun afterEnd(index: Int, count: Int): Int? = (index + 1).takeIf { it < count }

    /** The playlist [items] started at [start] (clamped; an empty list never reaches a player). */
    fun startIndex(start: Int, count: Int): Int = start.coerceIn(0, (count - 1).coerceAtLeast(0))
}
