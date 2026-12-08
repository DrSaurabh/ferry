package app.ferry.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B19 (plan Ph23): "not found" only after 10 s of continuous failure; the same rule for the PC and the TV. */
class UnreachableTimerTest {
    private var now = 1_000_000L
    private fun timer() = UnreachableTimer({ now })

    @Test fun oneMissedProbeOnlyLooks() {
        val t = timer()
        assertEquals(Reach.Looking, t.probe(false))
        now += 3_000
        assertEquals(Reach.Looking, t.probe(false))
        assertEquals(3L, t.unreachableS())
    }

    @Test fun tenSecondsOfFailuresIsNotFound() {
        val t = timer()
        t.probe(false)
        now += 9_999
        assertEquals(Reach.Looking, t.probe(false))
        assertFalse(t.windowOver())
        now += 1
        assertTrue(t.windowOver())
        assertEquals(Reach.NotFound, t.probe(false))
        assertEquals(10L, t.unreachableS())
    }

    @Test fun oneAnswerEndsTheStreak() {
        val t = timer()
        t.probe(false)
        now += 8_000
        assertEquals(Reach.Reachable, t.probe(true))
        now += 4_000
        assertEquals("the window starts again at the next failure", Reach.Looking, t.probe(false))
        now += 9_000
        assertEquals(Reach.Looking, t.probe(false))
        now += 1_000
        assertEquals(Reach.NotFound, t.probe(false))
        assertEquals(Reach.Reachable, t.probe(true))
        assertEquals(0L, t.unreachableS())
    }

    @Test fun pcAndTvUseTheSameRuleWithTheirOwnLimit() {
        // The PC (ConnectionManager) and the TV (controller) each own a timer; a debug limit (UNREACHABLE_S) is honoured.
        val pc = timer()
        val tv = UnreachableTimer({ now }, limitMs = 2_000)
        pc.probe(false); tv.probe(false)
        now += 2_000
        assertEquals(Reach.Looking, pc.probe(false))
        assertEquals(Reach.NotFound, tv.probe(false))
        tv.reset()
        assertEquals(Reach.Looking, tv.probe(false))
    }
}
