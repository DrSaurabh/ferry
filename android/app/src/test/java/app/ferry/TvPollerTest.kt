package app.ferry

import app.ferry.cast.PollOwner
import app.ferry.cast.TvPollRule
import app.ferry.cast.TvPoller
import app.ferry.core.model.TvStateV2
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

/** M17, M25-C9, CP130: one poller — the cast service while a phone cast runs, else the visible controller; 1 s / 10 s / none. */
class TvPollerTest {
    @Test fun ownerAndInterval() {
        assertEquals(PollOwner.Service, TvPollRule.owner(castRunning = true, controllerVisible = true))
        assertEquals(PollOwner.Service, TvPollRule.owner(castRunning = true, controllerVisible = false))
        assertEquals(PollOwner.Controller, TvPollRule.owner(castRunning = false, controllerVisible = true))
        assertEquals(PollOwner.None, TvPollRule.owner(castRunning = false, controllerVisible = false))
        assertEquals(1_000L, TvPollRule.intervalMs(castRunning = true, controllerVisible = true))
        assertEquals(10_000L, TvPollRule.intervalMs(castRunning = true, controllerVisible = false))
        assertEquals(1_000L, TvPollRule.intervalMs(castRunning = false, controllerVisible = true))
        assertNull(TvPollRule.intervalMs(castRunning = false, controllerVisible = false))
    }

    @Test fun runsUntilNoIntervalAndLogsStartAndStopOnce() = runBlocking {
        val events = ArrayList<String>()
        var visible = true
        var polls = 0
        val p = TvPoller(PollOwner.Controller, { if (visible) 1L else null }, {
            polls++
            if (polls == 3) visible = false // the controller left the screen
            TvStateV2(api = 2, playing = polls % 2 == 0)
        }, { name, kv -> events += name + kv.joinToString("") { " ${it.first}=${it.second}" } })
        val seen = ArrayList<Boolean>()
        p.run({ seen += it.playing; true }, { true })
        assertEquals(3, polls)
        assertEquals(listOf(false, true, false), seen)
        assertEquals(listOf("poll.start what=controller interval=1", "poll.stop what=controller"), events)
    }

    @Test fun failureHandlerCanStopIt() = runBlocking {
        val events = ArrayList<String>()
        var fails = 0
        val p = TvPoller(PollOwner.Service, { 1L }, { throw IOException("gone") }, { n, _ -> events += n })
        p.run({ true }, { fails++; fails < 3 })
        assertEquals(3, fails)
        assertEquals(listOf("poll.start", "poll.stop"), events)
    }

    @Test fun nothingPollsWithoutAnOwner() = runBlocking {
        val events = ArrayList<String>()
        var polls = 0
        TvPoller(PollOwner.None, { null }, { polls++; TvStateV2() }, { n, _ -> events += n }).run({ true }, { true })
        assertEquals(0, polls)
        assertEquals(emptyList<String>(), events)
    }
}
