package app.ferry

import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueuePc
import app.ferry.core.queue.SendQueue
import app.ferry.queue.SendQueueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Ph15 (plan §2.6, M1, M5, PO2): the send-queue file and its copies. */
class SendQueueStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var cancels = 0
    private fun store(dir: File = tmp.root, write: (File, String) -> Unit = { f, t -> f.writeText(t) }) =
        SendQueueStore(dir, { cancels++ }, { println(it) }, write)

    private fun queue(vararg items: QueueItem) =
        SendQueue(createdMs = 1_764_000_000_000, batch = "3f2a", pc = QueuePc("id1", "Saurabhs-PC", "192.168.1.20:8765"), items = items.toList())

    private val media = QueueItem("IMG_1.jpg", 4_200_000, 1764, true, "media:content://media/external/images/media/1234", "image/jpeg", id = 1)
    private val copy = QueueItem("doc.pdf", 1000, null, false, "copy:pending/3f2a-1-doc.pdf", id = 2)

    @Test fun roundTrip() {
        val s = store()
        val q = queue(media, copy)
        assertTrue(s.write(q))
        assertEquals(q, store().read())
        val text = File(tmp.root, SendQueueStore.NAME).readText()
        assertTrue(text, text.contains("\"schema\":1") && text.contains("\"created_ms\"") && text.contains("\"mtime_ms\""))
    }

    @Test fun crashWhileWritingKeepsTheOldFile() {
        assertTrue(store().write(queue(media)))
        val crashing = store(write = { f, t ->
            f.writeText(t.take(10)) // half the text, then the "crash"
            throw IOException("simulated crash")
        })
        assertFalse(crashing.write(queue(media, copy)))
        assertEquals(queue(media), store().read())
        assertFalse(File(tmp.root, SendQueueStore.NAME + ".tmp").exists())
    }

    @Test fun unknownSchemaIsRenamedBad() {
        File(tmp.root, SendQueueStore.NAME).writeText("""{"schema":2,"created_ms":1,"batch":"x","pc":{"name":"P"},"items":[]}""")
        assertNull(store().read())
        assertFalse(File(tmp.root, SendQueueStore.NAME).exists())
        assertTrue(File(tmp.root, SendQueueStore.BAD).exists())
    }

    @Test fun brokenJsonIsRenamedBad() {
        File(tmp.root, SendQueueStore.NAME).writeText("{not json")
        assertNull(store().read())
        assertTrue(File(tmp.root, SendQueueStore.BAD).exists())
    }

    @Test fun copyDeletedOnlyAfterDeliveredOrCancel() {
        val pending = File(tmp.root, "pending").apply { mkdirs() }
        val copyFile = File(pending, "3f2a-1-doc.pdf").apply { writeText("x") }
        val copy2 = copy.copy(name = "b.pdf", ref = "copy:pending/3f2a-2-b.pdf", id = 3)
        val copyFile2 = File(pending, "3f2a-2-b.pdf").apply { writeText("y") }
        val s = store()
        s.write(queue(media, copy, copy2))
        s.finished(copy, delivered = false) // failed: the copy stays
        assertTrue(copyFile.exists())
        assertEquals(listOf(media, copy2), s.read()!!.items)
        s.finished(copy2, delivered = true) // saved / already on the PC: the copy goes
        assertFalse(copyFile2.exists())
        s.delete("cancelled") // Cancel: everything goes
        assertFalse(copyFile.exists())
        assertFalse(File(tmp.root, SendQueueStore.NAME).exists())
        assertNull(s.queue.value)
    }

    @Test fun deleteCancelsThePeriodicCheck() { // [PO2]
        val s = store()
        s.write(queue(media))
        s.delete("send ended")
        assertEquals(1, cancels)
    }
}
