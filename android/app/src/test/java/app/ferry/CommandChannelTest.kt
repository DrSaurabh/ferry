package app.ferry

import app.ferry.core.model.ControlRequest
import app.ferry.ui.phone.controller.CommandChannel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** CS12 (Ph29b, design §5.2.3): one request in flight, in order, against a slow fake TV. */
@OptIn(ExperimentalCoroutinesApi::class)
class CommandChannelTest {
    @Test fun quickTapsArriveInOrderOneAtATime() = runTest {
        val got = mutableListOf<String>()
        var inFlight = 0
        var maxInFlight = 0
        val ch = CommandChannel(backgroundScope, { testScheduler.currentTime }) { c ->
            inFlight++; maxInFlight = maxOf(maxInFlight, inFlight)
            delay(if (got.isEmpty()) 700 else 50) // the first answer is slow (busy TV)
            got += c.action + (c.key ?: "")
            inFlight--
        }
        ch.send(ControlRequest(ControlRequest.TOGGLE))
        ch.send(ControlRequest(ControlRequest.KEY, key = "right"))
        ch.send(ControlRequest(ControlRequest.KEY, key = "ok"))
        ch.send(ControlRequest(ControlRequest.NEXT))
        delay(5_000) // lets the background worker run (advanceUntilIdle ignores backgroundScope)
        assertEquals(listOf("toggle", "keyright", "keyok", "next"), got)
        assertEquals(1, maxInFlight)
    }

    @Test fun aFailedRequestDoesNotStopTheChannel() = runTest {
        val got = mutableListOf<String>()
        val ch = CommandChannel(backgroundScope, { testScheduler.currentTime }) { c ->
            if (c.action == ControlRequest.PREV) throw IOException("TV gone")
            got += c.action
        }
        ch.send(ControlRequest(ControlRequest.PREV))
        ch.send(ControlRequest(ControlRequest.NEXT))
        delay(5_000) // lets the background worker run (advanceUntilIdle ignores backgroundScope)
        assertEquals(listOf("next"), got)
    }

    @Test fun aSlowTvGetsOnlyTheLatestLevelAndTheTapAfterIt() = runTest {
        val got = mutableListOf<ControlRequest>()
        val ch = CommandChannel(backgroundScope, { testScheduler.currentTime }) { c -> delay(400); got += c }
        for (i in 0..40) { // a 2-s drag, a value every 50 ms
            ch.sendLatest(ControlRequest(ControlRequest.ZOOM, level = 1.0 + i * 0.05))
            delay(50)
        }
        ch.send(ControlRequest(ControlRequest.ZOOM, zoom = "fit"))
        delay(5_000) // lets the background worker run (advanceUntilIdle ignores backgroundScope)
        val levels = got.mapNotNull { it.level }
        assertTrue("few levels to a slow TV: ${levels.size}", levels.size <= 7)
        assertEquals(3.0, levels.last(), 1e-9) // the drag's last value is delivered
        assertEquals("fit", got.last().zoom) // and the tap comes after it
    }
}
