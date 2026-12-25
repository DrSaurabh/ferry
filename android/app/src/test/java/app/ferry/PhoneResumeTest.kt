package app.ferry

import app.ferry.player.PhoneResume
import app.ferry.player.PhoneResume.Stop
import app.ferry.player.ResumeRule
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2.3 RF2 (A2, H220): where the phone's viewer starts a PC video, and what a stop does with the saved place. */
class PhoneResumeTest {
    private val dur = 600_000L

    private fun stop(pos: Long, reached: Boolean = true, idle: Boolean = false, ended: Boolean = false, durMs: Long = dur) =
        PhoneResume.onStop(reached, idle, ended, pos, durMs)

    @Test
    fun startsAtTheSavedPlaceOnlyBetweenTheEdges() {
        fun start(pos: Long, durMs: Long = dur) = PhoneResume.startMs(ResumeRule.Entry(pos, durMs, 1))
        assertEquals(0, PhoneResume.startMs(null))
        assertEquals(0, start(30_000))
        assertEquals(30_001, start(30_001))
        assertEquals(569_999, start(569_999))
        assertEquals(0, start(570_000)) // 30 s before the end
        assertEquals(0, start(31_000, 60_000)) // a clip of a minute always starts at 0
        assertEquals(45_000, start(45_000, -1)) // duration unknown
    }

    @Test
    fun aStopSavesTheMiddleAndForgetsTheRest() {
        assertEquals(Stop.SAVE, stop(30_001))
        assertEquals(Stop.SAVE, stop(569_999))
        assertEquals(Stop.CLEAR, stop(0))
        assertEquals("a quick look takes no room in the store", Stop.CLEAR, stop(30_000))
        assertEquals("95 %", Stop.CLEAR, stop(570_000))
        assertEquals(Stop.CLEAR, stop(600_000, ended = true))
        assertEquals(Stop.SAVE, stop(45_000, durMs = -1))
    }

    @Test
    fun nothingIsTouchedBeforeThePictureOrWithoutAPlayer() {
        // A PC that doesn't answer, a quick swipe, an error: position 0 (or the start position) must not win.
        assertEquals(Stop.NOTHING, stop(0, reached = false))
        assertEquals(Stop.NOTHING, stop(45_000, reached = false))
        assertEquals(Stop.NOTHING, stop(0, idle = true))
        assertEquals(Stop.NOTHING, stop(0, reached = false, ended = true))
    }
}
