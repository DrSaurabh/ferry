package app.ferry.core.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** M210 frame targets (U `FrameStepTest`). */
class FrameStepTest {
    /** Frame timelines in µs: constant fps rounded like a real stream, and a VFR list. */
    private fun cfr(fps: Double, n: Int) = List(n) { Math.round(it * 1_000_000.0 / fps) }
    private val vfr: List<Long> = run {
        val gaps = listOf(33_000L, 42_000L, 33_000L, 33_000L, 42_000L, 42_000L, 33_000L, 40_000L, 33_000L, 42_000L)
        var t = 0L
        List(120) { i -> t.also { t += gaps[i % gaps.size] } }
    }

    /** B356: ExoPlayer's EXACT seek shows the first frame with PTS ≥ target; M210's model was the last one ≤ target. */
    private fun shown(frames: List<Long>, targetUs: Long, atOrAfter: Boolean): Int =
        if (atOrAfter) frames.indexOfFirst { it >= targetUs }.let { if (it < 0) frames.lastIndex else it }
        else frames.indexOfLast { it <= targetUs }.coerceAtLeast(0)

    /**
     * Plays to [startIndex] (frames rendered one by one), then steps [dir] [steps] times, rendering each landed frame
     * as the player would; every step must move exactly one frame.
     */
    private fun walk(frames: List<Long>, fps: Float?, startIndex: Int, dir: Int, steps: Int) {
        for (atOrAfter in listOf(true, false)) {
            val fs = FrameStep(atOrAfter) { fps }
            for (i in 0..startIndex) fs.onFrame(frames[i])
            var at = startIndex
            repeat(steps) { n ->
                val landed = shown(frames, fs.targetUs(dir, frames[at]), atOrAfter)
                assertEquals("step ${n + 1} dir $dir from frame $at (atOrAfter=$atOrAfter)", at + dir, landed)
                at = landed
                fs.onFrame(frames[at])
            }
        }
    }

    @Test
    fun forwardAndBackLandOnTheNeighbour() {
        for (fps in listOf(23.976, 29.97, 30.0, 59.94)) {
            val frames = cfr(fps, 400)
            walk(frames, fps.toFloat(), 100, 1, 50)
            walk(frames, fps.toFloat(), 300, -1, 50)
            // Without any format frame rate the measured interval is kept across back steps.
            walk(frames, null, 300, -1, 50)
        }
    }

    @Test
    fun variableFrameRate() {
        walk(vfr, null, 40, 1, 30)
        walk(vfr, null, 100, -1, 30)
    }

    /** B7 (CO209): jumps while paused (±10 s, the seek bar) between steps: every step still moves exactly one frame. */
    @Test
    fun jumpsWhilePausedAreNotFrameGaps() {
        val frames = cfr(29.97, 3_000)
        for (fps in listOf(29.97f, null)) for (dir in listOf(1, -1)) for (first in listOf(1, -1, 0)) {
            val fs = FrameStep { fps }
            for (i in 0..600) fs.onFrame(frames[i])
            var at = 600
            fun step(d: Int) {
                val landed = shown(frames, fs.targetUs(d, frames[at]), true)
                assertEquals("fps $fps first $first dir $d from $at", at + d, landed)
                at = landed
                fs.onFrame(frames[at])
            }
            fun jump(n: Int) { at += n; fs.onFrame(frames[at]) }
            if (first != 0) step(first)
            for (n in listOf(300, 300, -300, 900, 40)) {
                jump(n)
                step(dir)
                step(dir)
            }
        }
        // R206: a slow drag of the seek bar draws frames 50–250 ms apart; the measured interval stays.
        val drag = FrameStep()
        for (i in 0..30) drag.onFrame(frames[i])
        val one = drag.intervalUs()
        for (i in 32..60 step 3) { drag.jumped(); drag.onFrame(frames[i]) }
        assertEquals(one, drag.intervalUs())
        val slow = FrameStep { 2f } // a 2 fps recording: its frames are 500 ms apart
        for (i in 0..5) slow.onFrame(i * 500_000L)
        assertEquals(500_000L, slow.intervalUs())
    }

    @Test
    fun intervalFallbacks() {
        assertEquals(FrameStep.FALLBACK_US, FrameStep().intervalUs())
        assertEquals(33L, FrameStep().frameMs())
        assertEquals(41_708L, FrameStep { 23.976f }.intervalUs())
        assertEquals(42L, FrameStep { 23.976f }.frameMs())
        val fs = FrameStep { 25f }
        fs.onFrame(0)
        fs.onFrame(16_683)
        fs.onFrame(33_367)
        assertEquals(17L, fs.frameMs())
        fs.reset() // new media: back to the format's rate
        assertEquals(40_000L, fs.intervalUs())
        assertEquals(0L, FrameStep().targetUs(-1, 0))
    }
}

/** R23 (U `SpeedRulesTest`). */
class SpeedRulesTest {
    @Test
    fun labelsAndChip() {
        assertEquals(listOf("0.5×", "0.75×", "1×", "1.25×", "1.5×", "2×"), ControlV3.SPEEDS.map { SpeedRules.label(it) })
        assertFalse(SpeedRules.showChip(1.0))
        assertTrue(SpeedRules.showChip(1.5))
    }

    @Test
    fun menuRowSteps() {
        assertEquals(1.25, SpeedRules.step(1.0, 1), 0.0)
        assertEquals(0.75, SpeedRules.step(1.0, -1), 0.0)
        assertEquals(2.0, SpeedRules.step(2.0, 1), 0.0)
        assertEquals(0.5, SpeedRules.step(0.5, -1), 0.0)
        assertEquals(1.25, SpeedRules.step(1.1, 1), 0.0) // unknown value → from 1×
    }

    @Test
    fun passthroughIsIgnored() {
        assertNull(SpeedRules.result(1.5, 1.5))
        assertEquals(ControlV3.PASSTHROUGH, SpeedRules.result(1.5, 1.0))
    }
}

/** R24 (U `LoopRulesTest`). */
class LoopRulesTest {
    @Test
    fun setStartThenEnd() {
        val l = LoopRules()
        assertNull(l.op(ControlV3.LOOP_SET_A, 10_000))
        assertNull(l.active)
        assertNull(l.onReachedB())
        assertEquals(ControlV3.LOOP_TOO_SHORT, l.op(ControlV3.LOOP_SET_B, 10_500))
        assertNull(l.op(ControlV3.LOOP_SET_B, 20_000))
        assertEquals(10_000L to 20_000L, l.active)
        assertEquals(10_000L, l.onReachedB())
        assertEquals(10_000L, l.onReachedB())
        assertEquals(2, l.jumps)
        assertEquals(ControlV3.LOOP_TOO_SHORT, l.op(ControlV3.LOOP_SET_A, 19_500))
        assertEquals(10_000L to 20_000L, l.active) // a refused mark changes nothing
        assertNull(l.op(ControlV3.LOOP_CLEAR, 0))
        assertNull(l.active)
        assertEquals(2, l.jumps)
    }

    @Test
    fun draggedMarksAndSeeks() {
        val l = LoopRules()
        assertEquals(ControlV3.LOOP_TOO_SHORT, l.marks(5_000, 5_999))
        assertEquals(ControlV3.LOOP_TOO_SHORT, l.marks(9_000, 2_000))
        assertNull(l.active)
        assertNull(l.marks(5_000, 6_000))
        assertFalse(l.onUserSeek(5_500)) // inside [A, B] keeps the loop
        assertEquals(5_000L to 6_000L, l.active)
        assertTrue(l.onUserSeek(30_000)) // outside clears it
        assertNull(l.active)
        assertFalse(l.onUserSeek(1_000))
    }

    @Test
    fun newMediaResets() {
        val l = LoopRules()
        l.marks(0, 2_000)
        l.onReachedB()
        l.reset()
        assertNull(l.active)
        assertEquals(0, l.jumps)
    }
}

/** R24 [PS220b]: the loop marks on the TV's seek bar — which times are drawn and where they sit. */
class LoopMarksTest {
    @Test fun marksDrawnForWhatIsSet() {
        assertEquals(listOf<Long>(), LoopMarks.times(null, null).toList())
        assertEquals(listOf(2_000L), LoopMarks.times(2_000, null).toList())
        assertEquals(listOf(5_000L), LoopMarks.times(null, 5_000).toList())
        assertEquals(listOf(2_000L, 5_000L), LoopMarks.times(2_000, 5_000).toList())
    }

    @Test fun positionsOnTheBar() {
        assertEquals(0.25f, LoopMarks.fraction(15_000, 60_000), 0.0001f)
        assertEquals(0.75f, LoopMarks.fraction(45_000, 60_000), 0.0001f)
        assertEquals(1f, LoopMarks.fraction(70_000, 60_000), 0.0001f) // past the end: at the end
        assertEquals(0f, LoopMarks.fraction(5_000, 0), 0.0001f) // duration not known yet
    }
}
