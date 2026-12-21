package app.ferry

import app.ferry.core.cast.ControlV3
import app.ferry.core.model.ControlRequest
import app.ferry.ui.phone.controller.CommandChannel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R21 / B16 (Ph29b): continuous values are conflated — ≤ 10/s (zoom, volume), ≤ 5/s (scrub), last value delivered. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConflateTest {
    @Test fun levelsAtMostTenPerSecondLastDelivered() = runTest {
        val at = mutableListOf<Pair<Long, Int>>()
        val ch = CommandChannel(backgroundScope, { testScheduler.currentTime }) { c -> at += testScheduler.currentTime to c.level!!.toInt() }
        for (i in 0..100) { // a fast TV, a value every 10 ms for 1 s
            ch.sendLatest(ControlRequest(ControlRequest.VOLUME, level = i.toDouble()))
            delay(10)
        }
        delay(5_000) // lets the background worker run (advanceUntilIdle ignores backgroundScope)
        assertTrue("≤ 12 sends in 1.1 s: ${at.size}", at.size <= 12)
        at.zipWithNext().forEach { (a, b) -> assertTrue("100 ms apart: $a $b", b.first - a.first >= 100) }
        assertEquals(100, at.last().second)
    }

    @Test fun scrubMovesAtMostFivePerSecondThenEndInOrder() = runTest {
        val got = mutableListOf<Pair<Long, ControlRequest>>()
        val ch = CommandChannel(backgroundScope, { testScheduler.currentTime }) { c -> got += testScheduler.currentTime to c }
        ch.send(ControlRequest(ControlV3.SCRUB, phase = ControlV3.PHASE_START, positionMs = 0))
        for (i in 1..50) {
            ch.sendLatest(ControlRequest(ControlV3.SCRUB, phase = ControlV3.PHASE_MOVE, positionMs = i * 1000L))
            delay(20)
        }
        ch.send(ControlRequest(ControlV3.SCRUB, phase = ControlV3.PHASE_END, positionMs = 50_000))
        delay(5_000) // lets the background worker run (advanceUntilIdle ignores backgroundScope)
        val moves = got.filter { it.second.phase == ControlV3.PHASE_MOVE }
        assertEquals(ControlV3.PHASE_START, got.first().second.phase)
        assertEquals(ControlV3.PHASE_END, got.last().second.phase)
        assertTrue("≤ 6 moves in 1 s: ${moves.size}", moves.size <= 6)
        // the move flushed ahead of `end` may come early; the timed ones are ≥ 200 ms apart
        moves.dropLast(1).zipWithNext().forEach { (a, b) -> assertTrue(b.first - a.first >= 200) }
    }

    @Test fun zoomAndVolumeHaveTheirOwnSlots() = runTest {
        val got = mutableListOf<ControlRequest>()
        val ch = CommandChannel(backgroundScope, { testScheduler.currentTime }) { c -> got += c }
        ch.sendLatest(ControlRequest(ControlRequest.ZOOM, level = 2.0))
        ch.sendLatest(ControlRequest(ControlRequest.VOLUME, level = 5.0))
        delay(5_000) // lets the background worker run (advanceUntilIdle ignores backgroundScope)
        assertEquals(setOf(ControlRequest.ZOOM, ControlRequest.VOLUME), got.map { it.action }.toSet())
    }
}
