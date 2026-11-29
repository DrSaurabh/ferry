package app.ferry

import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueuePc
import app.ferry.core.queue.SendQueue
import app.ferry.queue.ResumeAction
import app.ferry.queue.ResumeDecision
import org.junit.Assert.assertEquals
import org.junit.Test

/** Ph15 (M5, M25-C7, C12, PO2): what one periodic check does. */
class ResumeDecisionTest {
    private val now = 1_764_000_000_000L
    private val hour = 3_600_000L
    private val q = SendQueue(createdMs = now, batch = "b", pc = QueuePc(name = "PC"), items = listOf(QueueItem("a.jpg", 1, ref = "media:x")))

    private fun decide(queue: SendQueue? = q, since: Long = now - hour, wifi: Boolean = true, found: Boolean = true, exempt: Boolean = true) =
        ResumeDecision.decide(queue, now, since, wifi, found, exempt)

    @Test fun wifiOffSkips() = assertEquals(ResumeAction.Skip("no_wifi"), decide(wifi = false))
    @Test fun pcNotFoundSkips() = assertEquals(ResumeAction.Skip("pc_not_found"), decide(found = false))
    @Test fun pcFoundAndExemptStartsTheService() = assertEquals(ResumeAction.StartService, decide())
    @Test fun pcFoundWithoutExemptionPostsTapToSend() = assertEquals(ResumeAction.PostTapToSend, decide(exempt = false))
    @Test fun refusedStartPostsTapToSend() = assertEquals(ResumeAction.PostTapToSend, ResumeDecision.startRefused())
    @Test fun afterThreeDaysChecksStop() = assertEquals(ResumeAction.StopChecks("three_days"), decide(since = now - 73 * hour))
    @Test fun justUnderThreeDaysGoesOn() = assertEquals(ResumeAction.StartService, decide(since = now - 71 * hour))
    @Test fun noQueueStopsChecks() = assertEquals(ResumeAction.StopChecks("no_queue"), decide(queue = null))
    @Test fun emptyQueueStopsChecks() = assertEquals(ResumeAction.StopChecks("no_queue"), decide(queue = q.copy(items = emptyList())))
    @Test fun onlyShareAgainItemsStopChecks() =
        assertEquals(ResumeAction.StopChecks("no_queue"), decide(queue = q.copy(items = listOf(QueueItem("s.pdf", 1, ref = "uri:x", state = QueueItem.SHARE_AGAIN)))))
}
