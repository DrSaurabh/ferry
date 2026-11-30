package app.ferry

import app.ferry.cast.IdleRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** M17, M25-C4 (P14): a cast ends after 10 min not playing **and** without a command; locks only while a video plays. */
class IdleRuleTest {
    private val min = 60_000L

    @Test fun notPlayingAndNoCommandForTenMinutesIsIdle() {
        val r = IdleRule(0)
        r.onState(false, 0)
        assertFalse(r.idle(9 * min + 59_000))
        assertTrue(r.idle(10 * min))
    }

    @Test fun playingIsNeverIdle() {
        val r = IdleRule(0)
        for (t in 0..30L) r.onState(true, t * min)
        assertFalse(r.idle(30 * min))
        // paused at 30 min: idle 10 min later, not before
        r.onState(false, 30 * min + 1_000)
        assertFalse(r.idle(39 * min))
        assertTrue(r.idle(40 * min + 1_000))
    }

    @Test fun anyCommandResetsTheClock() {
        val r = IdleRule(0)
        r.onState(false, 0)
        r.onCommand(8 * min) // a key, a seek, next…
        assertFalse(r.idle(12 * min))
        assertTrue(r.idle(18 * min))
    }

    @Test fun shortDebugLimit() {
        val r = IdleRule(0, limitMs = 5_000)
        r.onState(false, 1_000)
        assertFalse(r.idle(4_000))
        assertTrue(r.idle(6_000))
    }

    @Test fun locksOnlyWhileAVideoPlays() {
        assertTrue(IdleRule.wantLocks("video", true))
        assertFalse("released on pause", IdleRule.wantLocks("video", false))
        assertFalse("a slideshow needs no locks", IdleRule.wantLocks("photos", true))
        assertFalse(IdleRule.wantLocks("idle", false))
        assertFalse(IdleRule.wantLocks(null, true))
    }
}
