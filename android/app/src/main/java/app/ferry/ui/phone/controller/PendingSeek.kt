package app.ferry.ui.phone.controller

import kotlin.math.abs

/**
 * B16 (design §5.2.4; `PendingSeekTest`): after the finger leaves the seek bar the phone shows the chosen position
 * until the TV's state position is within ±1.5 s of it, or 4 s pass; polls in between do not move the thumb back.
 */
class PendingSeek(private val now: () -> Long) {
    private var target: Long? = null
    private var since = 0L

    val pending: Boolean get() = target != null

    fun set(positionMs: Long) {
        target = positionMs
        since = now()
    }

    fun clear() {
        target = null
    }

    /** The position to show for the TV's reported [tvPositionMs]. */
    fun shown(tvPositionMs: Long): Long {
        val t = target ?: return tvPositionMs
        if (abs(tvPositionMs - t) <= NEAR_MS || now() - since >= HOLD_MS) {
            target = null
            return tvPositionMs
        }
        return t
    }

    companion object {
        const val NEAR_MS = 1_500L
        const val HOLD_MS = 4_000L
    }
}
