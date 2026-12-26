package app.ferry

import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueuePc
import app.ferry.core.queue.SendQueue
import app.ferry.core.upload.EngineState
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.ItemRow
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.Summary
import app.ferry.queue.CopyFs
import app.ferry.queue.PendingCopier
import app.ferry.queue.QueueKeeper
import app.ferry.queue.SendQueueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream

/** A7 (CS1, CO14, CS10, CS14): the send queue kept in step with the engine, incl. Retry / Send anyway. */
class QueueKeeperTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store() = SendQueueStore(tmp.root, {}, { println(it) })

    private fun keeper(s: SendQueueStore) = QueueKeeper(s, { PendingCopier(NoFs) }, { QueuePc(name = "PC") }, { 1L })

    private object NoFs : CopyFs {
        override fun freeBytes() = 0L
        override fun open(item: QueueItem): InputStream = throw UnsupportedOperationException()
        override fun write(path: String, src: InputStream) = throw UnsupportedOperationException()
        override fun delete(path: String) {}
    }

    /** A shared item that was already copied to `files/pending/` (a resumed send). */
    private fun copyItem(id: Long): QueueItem {
        val path = "${SendQueueStore.PENDING}/b-$id-f$id.jpg"
        File(tmp.root, path).apply { parentFile!!.mkdirs(); writeText("x$id") }
        return QueueItem("f$id.jpg", 2, ref = QueueItem.COPY + path, id = id)
    }

    private fun copyFile(id: Long) = File(tmp.root, "${SendQueueStore.PENDING}/b-$id-f$id.jpg")

    private fun state(phase: Phase, vararg rows: Pair<Long, ItemStatus>, stop: StopReason? = null) = EngineState(
        phase = phase,
        items = rows.map { (id, st) -> ItemRow(id, "f$id.jpg", 2, false, st) },
        sentBytes = 0, totalBytes = 0, speedBps = 0, etaSeconds = null, pcName = "PC",
        summary = if (phase == Phase.Finished) Summary(0, 0, 0, 0, 0, 0, 0, stop) else null,
    )

    private val saved = ItemStatus.Saved("x", false)
    private val failed = ItemStatus.Failed(FailReason.ConnectionKeptDropping)
    private val handed = ItemStatus.NotSent(StopReason.HandedOver)

    @Test fun endedRowsLeaveTheQueueAndSavedCopiesGo() {
        val s = store()
        val k = keeper(s)
        k.newRun("b")
        k.added(listOf(copyItem(1), copyItem(2), copyItem(3)))
        k.onState(state(Phase.Sending, 1L to saved, 2L to ItemStatus.Waiting, 3L to ItemStatus.Waiting))
        assertEquals(listOf(2L, 3L), s.read()!!.items.map { it.id })
        assertFalse(copyFile(1).exists())
        assertTrue(copyFile(2).exists())
    }

    @Test fun retryAfterAFinishedRunIsSavedAtTheHandOver() { // CS1
        val s = store()
        val k = keeper(s)
        k.newRun("b")
        k.added(listOf(copyItem(1), copyItem(2)))
        k.onState(state(Phase.Finished, 1L to saved, 2L to failed))
        assertNull(s.read())
        assertTrue("CO14: the failed row's copy stays for Retry", copyFile(2).exists())
        k.rearm(listOf(2L)) // Transfers.retry()
        k.onState(state(Phase.Finished, 1L to saved, 2L to failed)) // a late old state is ignored
        k.onState(state(Phase.WaitingForPc, 1L to saved, 2L to ItemStatus.Waiting))
        k.onState(state(Phase.Queued, 1L to saved, 2L to handed)) // hand-over
        assertTrue(k.save())
        assertEquals(listOf(2L), s.read()!!.items.map { it.id })
        assertTrue(copyFile(2).exists())
    }

    @Test fun finishedWithProblemsKeepsCopiesForRetryAndSendAnyway() { // CO14
        val s = store()
        val k = keeper(s)
        k.newRun("b")
        k.added(listOf(copyItem(1), copyItem(2), copyItem(3), copyItem(4)))
        k.onState(state(Phase.Sending, 3L to ItemStatus.AlreadyOnPc("f3.jpg"), 4L to ItemStatus.Waiting))
        assertTrue("Send anyway still needs the copy", copyFile(3).exists())
        k.onState(
            state(
                Phase.Finished, 1L to saved, 2L to ItemStatus.NotSent(StopReason.DiskFull(10)),
                3L to ItemStatus.AlreadyOnPc("f3.jpg"), 4L to ItemStatus.Unreadable, stop = StopReason.DiskFull(10),
            ),
        )
        assertFalse(copyFile(1).exists())
        assertTrue(copyFile(2).exists())
        assertTrue(copyFile(3).exists())
        assertFalse(copyFile(4).exists())
        k.done() // 2.3: the copies are the run's own, they go with its Done
        assertFalse(copyFile(2).exists())
        assertFalse(copyFile(3).exists())
    }

    @Test fun cancelDeletesEverything() {
        val s = store()
        val k = keeper(s)
        k.newRun("b")
        k.added(listOf(copyItem(1), copyItem(2)))
        k.onState(state(Phase.Finished, 1L to ItemStatus.Cancelled, 2L to ItemStatus.NotSent(StopReason.Cancelled), stop = StopReason.Cancelled))
        assertNull(s.read())
        assertFalse(copyFile(1).exists())
        assertFalse(copyFile(2).exists())
    }

    @Test fun sendAnywayRowIsQueuedAgain() { // CS1
        val s = store()
        val k = keeper(s)
        k.newRun("b")
        k.added(listOf(copyItem(1)))
        k.onState(state(Phase.Finished, 1L to ItemStatus.AlreadyOnPc("f1.jpg")))
        k.rearm(listOf(1L))
        k.onState(state(Phase.Sending, 1L to ItemStatus.Sending(0, 2)))
        k.onState(state(Phase.Queued, 1L to handed))
        assertEquals(listOf(1L), s.read()!!.items.map { it.id })
        assertTrue(copyFile(1).exists())
    }

    @Test fun lastRowEndingOutsideTheRunEndLeavesNoStaleFile() { // CS10
        val s = store()
        val k = keeper(s)
        k.newRun("b")
        k.added(listOf(copyItem(1)))
        assertTrue(File(tmp.root, SendQueueStore.NAME).exists())
        k.onState(state(Phase.Queued, 1L to saved))
        assertFalse(File(tmp.root, SendQueueStore.NAME).exists())
        assertFalse(k.save())
    }

    @Test fun rowThatFailsAgainBeforeARunningStateIsSeenLeavesTheQueue() { // re-check R2
        val s = store()
        val k = keeper(s)
        k.newRun("b")
        k.added(listOf(copyItem(1), copyItem(2)))
        k.onState(state(Phase.Sending, 1L to failed, 2L to ItemStatus.Waiting))
        k.rearm(listOf(1L), mapOf(1L to failed))
        k.onState(state(Phase.Sending, 1L to failed, 2L to ItemStatus.Waiting)) // the old state: ignored
        assertEquals(listOf(2L, 1L), s.read()!!.items.map { it.id })
        val again = ItemStatus.Failed(FailReason.ConnectionKeptDropping) // a new end, the running state was skipped
        k.onState(state(Phase.Sending, 1L to again, 2L to ItemStatus.Waiting))
        assertEquals(listOf(2L), s.read()!!.items.map { it.id })
    }

    @Test fun leftoverCopiesAreSweptAtStart() { // re-check R1
        val s = store()
        val named = copyItem(1)
        copyItem(2) // a copy kept for a Retry that never came
        assertTrue(s.write(SendQueue(createdMs = 1, batch = "b", pc = QueuePc(name = "PC"), items = listOf(named))))
        assertEquals(1, store().sweepOrphans())
        assertTrue(copyFile(1).exists())
        assertFalse(copyFile(2).exists())
        s.delete("done")
        copyItem(3)
        assertEquals("no queue file: every copy is a leftover", 1, store().sweepOrphans())
    }

    @Test fun unreadableQueueFileKeepsEveryCopy() { // A7fix2 check N1
        val s = store()
        copyItem(4)
        s.file.parentFile!!.mkdirs()
        s.file.writeText("{ not a queue")
        assertEquals("unknown which copies are needed: none deleted", 0, store().sweepOrphans())
        assertTrue(copyFile(4).exists())
    }

    @Test fun twoCopyStepsNeverShareAPath() { // CS9
        val files = HashMap<String, String>()
        val fs = object : CopyFs {
            override fun freeBytes() = Long.MAX_VALUE / 4
            override fun open(item: QueueItem): InputStream = item.name.byteInputStream()
            override fun write(path: String, src: InputStream) { files[path] = src.readBytes().decodeToString() }
            override fun delete(path: String) { files.remove(path) }
            override fun exists(path: String) = path in files
        }
        val a = PendingCopier(fs).copyAll("b", listOf(QueueItem("IMG.jpg", 1, ref = "uri:content://a/1")))
        val b = PendingCopier(fs).copyAll("b", listOf(QueueItem("IMG.jpg", 1, ref = "uri:content://b/2")))
        assertNotEquals(a.single().ref, b.single().ref)
        assertEquals(2, files.size)
    }
}
