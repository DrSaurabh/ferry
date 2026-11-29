package app.ferry

import app.ferry.core.queue.QueueItem
import app.ferry.queue.CopyFs
import app.ferry.queue.CopySpaceRule
import app.ferry.queue.PendingCopier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/** Ph15 (M1, M25-C14): copies of shared items, free space against the remaining total. */
class CopySpaceRuleTest {
    private class FakeFs(var free: Long, val failOn: String? = null) : CopyFs {
        val files = LinkedHashMap<String, Long>()
        override fun freeBytes() = free
        override fun open(item: QueueItem): InputStream = ByteArrayInputStream(ByteArray(0)).also { opened += item.name }
        val opened = mutableListOf<String>()
        override fun write(path: String, src: InputStream) {
            files[path] = 1
            if (failOn != null && path.endsWith(failOn)) throw IOException("disk error half way")
            free -= 0
        }
        override fun delete(path: String) {
            files.remove(path)
        }
    }

    private val mb = 1L shl 20
    private fun item(name: String, size: Long, ref: String = "uri:content://x/$name") = QueueItem(name, size, ref = ref)

    @Test fun ruleUsesTheRemainingTotal() {
        assertTrue(CopySpaceRule.fits(1000 * mb, 499 * mb))
        assertFalse(CopySpaceRule.fits(1000 * mb, 500 * mb))
    }

    @Test fun allFitAllCopied() {
        val fs = FakeFs(2000 * mb)
        val out = PendingCopier(fs).copyAll("3f2a", listOf(item("a.jpg", 100 * mb), item("b.jpg", 100 * mb), item("m.jpg", 5, "media:content://media/1")))
        assertEquals(listOf("copy:pending/3f2a-0-a.jpg", "copy:pending/3f2a-1-b.jpg", "media:content://media/1"), out.map { it.ref })
        assertEquals(listOf("a.jpg", "b.jpg"), fs.opened) // media items are never copied
    }

    @Test fun remainingTotalTooBigMarksTheRestShareAgain() {
        // 900 MB free: 300 + 300 MB still to copy + 500 MB margin does not fit, although each one alone would.
        val fs = FakeFs(900 * mb)
        val out = PendingCopier(fs).copyAll("b", listOf(item("a.mp4", 300 * mb), item("b.mp4", 300 * mb)))
        assertEquals(listOf(QueueItem.SHARE_AGAIN, QueueItem.SHARE_AGAIN), out.map { it.state })
        assertTrue(fs.files.isEmpty())
    }

    @Test fun halfWrittenCopyIsDeleted() {
        val fs = FakeFs(5000 * mb, failOn = "b.jpg")
        val out = PendingCopier(fs).copyAll("b", listOf(item("a.jpg", mb), item("b.jpg", mb), item("c.jpg", mb)))
        assertEquals(listOf(QueueItem.TODO, QueueItem.SHARE_AGAIN, QueueItem.TODO), out.map { it.state })
        assertEquals(setOf("pending/b-0-a.jpg", "pending/b-2-c.jpg"), fs.files.keys)
    }
}
