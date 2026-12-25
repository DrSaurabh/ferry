package app.ferry

import app.ferry.core.Clock
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.OpenedSource
import app.ferry.core.upload.Phase
import app.ferry.core.upload.SourceMeta
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.UploadEngine
import app.ferry.core.upload.UploadItem
import app.ferry.core.upload.UploadSource
import app.ferry.core.upload.UploadTarget
import app.ferry.core.device.DeviceKey
import app.ferry.queue.HandOver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Ph15 (M14, M5): `TransferService.onTimeout` / the 10-min wait → the extracted [HandOver] → queue saved, Queued. */
@OptIn(ExperimentalCoroutinesApi::class)
class TransferServiceTimeoutTest {
    private val source = object : UploadSource {
        override val displayName = "a.jpg"
        override fun open(): OpenedSource = throw IOException("not opened in this test")
        override fun refresh() = SourceMeta(1, null)
    }

    @Test fun onTimeoutSavesTheQueueAndEndsHandedOver() = runTest {
        // No PC known at all: the engine waits (WaitingForPc) at once.
        val engine = UploadEngine(backgroundScope, { null }, { null }, Clock { testScheduler.currentTime },
            target = UploadTarget.of(DeviceKey(null, ""), "pc"))
        engine.add(listOf(UploadItem(1, source, "a.jpg", 1, 1), UploadItem(2, source, "b.jpg", 1, 1)))
        engine.state.first { it.phase == Phase.WaitingForPc }
        val steps = mutableListOf<String>()
        val ok = HandOver(
            stopEngine = { steps += "stop"; engine.handOver() },
            saveQueue = { steps += "save"; true },
            schedule = { steps += "schedule" },
        ).run("time_limit")
        assertTrue(ok)
        assertEquals(listOf("stop", "save", "schedule"), steps)
        val s = engine.awaitFinished()
        assertEquals(StopReason.HandedOver, s.stop)
        assertEquals(Phase.Queued, engine.state.value.phase)
        assertTrue(engine.state.value.items.all { it.status == ItemStatus.NotSent(StopReason.HandedOver) })
        assertEquals(listOf("a.jpg", "b.jpg"), engine.handedOverItems().map { it.name })
    }

    @Test fun nothingSavedSchedulesNothing() {
        val steps = mutableListOf<String>()
        val ok = HandOver({ steps += "stop" }, { false }, { steps += "schedule" }).run("wait_limit")
        assertEquals(false, ok)
        assertEquals(listOf("stop"), steps)
    }
}
