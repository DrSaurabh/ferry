package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.ControlV3
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.LoopInfo
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.tv.TvPlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph29a, R24, M219(3)): `loop {a_ms, b_ms}` 2–4 s → the player wraps from B to A at least once and the
 * position never runs past B + 1 s while the loop is on; a loop shorter than 1 s → `ignored:loop_too_short`; a seek
 * outside [A, B] clears it; `loop {op}` set_a / set_b / clear work at the current position.
 */
@RunWith(AndroidJUnit4::class)
class LoopTest {
    @Test
    fun loopWrapsAndClears() {
        val h = PlayerV3Helpers()
        h.withClip { t, host, _ ->
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlRequest.SEEK_TO, positionMs = 2_000)))
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlV3.LOOP, aMs = 2_000, bMs = 4_000)))
            h.waitState("loop in the state") { it.loop == LoopInfo(2_000, 4_000) }
            var maxPos = 0L
            SendHelpers.waitUntil("wrapped at least once", 20_000) {
                maxPos = maxOf(maxPos, t.main { host.player.currentPosition })
                host.loop.jumps >= 1
            }
            repeat(20) { // another 2 s of watching: never past B + 1 s
                maxPos = maxOf(maxPos, t.main { host.player.currentPosition })
                Thread.sleep(100)
            }
            Probe.record("loop", "jumps=${host.loop.jumps} max position $maxPos ms")
            assertTrue("position stayed < B + 1 s: $maxPos", maxPos < 5_000)
            SendHelpers.waitUntil("loop chip", 5_000) { TvPlayerState.loopChip != null }
            SendHelpers.settle()
            Shots.take("tv-loop")
            assertTrue(SendHelpers.logged("loop op=marks a_ms=2000 b_ms=4000 result=applied"))

            assertEquals(CastClient.Answer.Ignored(ControlV3.LOOP_TOO_SHORT), h.ctl(ControlRequest(ControlV3.LOOP, aMs = 2_000, bMs = 2_500)))
            assertEquals("the old loop stays", LoopInfo(2_000, 4_000), h.state().loop)
            // a seek outside [A, B] clears it
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlRequest.SEEK_TO, positionMs = 10_000)))
            h.waitState("loop cleared by the seek") { it.loop == null }
            // op form: set_a now, set_b 1.5 s later, then clear
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlV3.LOOP, op = ControlV3.LOOP_SET_A)))
            Thread.sleep(2_500) // ≥ 1 s of playing even if the seek to 10 s buffers a moment
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlV3.LOOP, op = ControlV3.LOOP_SET_B)))
            h.waitState("loop from set_a / set_b") { (it.loop?.let { l -> l.bMs - l.aMs } ?: 0) >= 1_000 }
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlV3.LOOP, op = ControlV3.LOOP_CLEAR)))
            h.waitState("cleared") { it.loop == null }
        }
    }
}
