package app.ferry.core.upload

import app.ferry.core.ANY_PC
import app.ferry.core.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** `UploadEngine` on real threads: what virtual time with its one thread can't show. */
class UploadEngineThreadsTest {
    /**
     * The end of a run is the last thing `state` says. The publisher once took its snapshot under the lock but wrote it after
     * the lock: when the run ended in between, "Sending" stood there for ever, `SendRuns` kept the run as the running one and
     * nothing in line behind it ever started (docs/build/2.3/sendruns.md).
     *
     * Holding the flow's own monitor stops everybody who is about to write to it, so the order of the two writes is decided by
     * the engine's lock alone. If the flow stops using that monitor, this test still passes, but proves nothing.
     */
    @Test
    fun aSnapshotFromBeforeTheEndNeverOverwritesTheEnd() = runBlocking {
        repeat(10) { round ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val fake = FakeApi(SystemClock)
                val sending = CompletableDeferred<(Long) -> Unit>()
                val end = CompletableDeferred<Unit>()
                fake.hook = { _, item, progress ->
                    sending.complete(progress)
                    end.await()
                    store(item)
                }
                val engine = UploadEngine(scope, { fake }, { null }, SystemClock, EngineConfig(progressEveryMs = 1), target = ANY_PC)
                engine.add(listOf(UploadItem(1, FakeSource(1_000, "a.jpg"), "a.jpg", 1_000, 1_600_000_000_000L, true)))
                val progress = withTimeout(10_000) { sending.await() }
                withTimeout(10_000) { engine.state.first { it.phase == Phase.Sending } }
                Thread.sleep(20)
                synchronized(engine.state) {
                    progress(500) // the publisher takes a snapshot of the running send …
                    Thread.sleep(50)
                    end.complete(Unit) // … and only then the send ends
                    Thread.sleep(50)
                }
                withTimeout(10_000) { engine.awaitFinished() }
                Thread.sleep(50)
                assertFalse(engine.isRunning)
                assertEquals("round $round", Phase.Finished, engine.state.value.phase)
            } finally {
                scope.cancel()
            }
        }
    }
}
