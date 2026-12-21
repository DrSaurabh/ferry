package app.ferry

import app.ferry.ui.phone.controller.PendingSeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B16 (Ph29b): the chosen position stays until the TV is within ±1.5 s of it or 4 s pass. */
class PendingSeekTest {
    private var t = 0L
    private val p = PendingSeek { t }

    @Test fun noPendingShowsTheTv() {
        assertEquals(5_000, p.shown(5_000))
        assertFalse(p.pending)
    }

    @Test fun oldPollsDoNotMoveTheThumbBack() {
        p.set(60_000)
        t = 500; assertEquals(60_000, p.shown(10_000))
        t = 1_500; assertEquals(60_000, p.shown(11_000))
        assertTrue(p.pending)
    }

    @Test fun nearEnoughEndsThePending() {
        p.set(60_000)
        t = 900; assertEquals(58_600, p.shown(58_600)) // within 1.5 s
        assertFalse(p.pending)
        t = 1_000; assertEquals(59_000, p.shown(59_000))
    }

    @Test fun fourSecondsEndThePending() {
        p.set(60_000)
        t = 3_999; assertEquals(60_000, p.shown(10_000))
        t = 4_000; assertEquals(10_000, p.shown(10_000))
        assertFalse(p.pending)
    }

    @Test fun aNewSeekRestartsTheHold() {
        p.set(60_000)
        t = 3_000; p.set(90_000)
        t = 6_000; assertEquals(90_000, p.shown(10_000))
        t = 7_000; assertEquals(10_000, p.shown(10_000))
    }
}
