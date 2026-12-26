package app.ferry

import app.ferry.core.fs.IncomingFile
import app.ferry.core.fs.Placed
import app.ferry.core.fs.RecvEvent
import app.ferry.core.model.ReceivedItem
import app.ferry.data.ReceivedStore
import app.ferry.share.ReceiveNotices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 2.3 Ph47 (design §3.2 Notice): what the bar and the notification count, and the list Received. */
class ReceiveNoticesTest {
    @get:Rule val tmp = TemporaryFolder()
    private var t = 5_000L
    private val n = ReceiveNotices { t }

    private fun file(i: Int, of: Int, batch: String = "b1", from: String = "Mia's phone") =
        IncomingFile("f$i", 10, null, "$batch;$i;$of", from, "phone")

    private fun begin(f: IncomingFile) = n.recv(RecvEvent(f, 0, null, null))
    private fun end(f: IncomingFile, dateKept: Boolean = true) = n.recv(RecvEvent(f, 10, Placed("saved", f.name, dateKept), null))
    private fun fail(f: IncomingFile) = n.recv(RecvEvent(f, 5, null, "cut"))
    private fun line() = n.list().joinToString { if (it.receiving) "${it.from}… ${it.current} of ${it.total}" else "${it.arrived} from ${it.from}" }

    @Test fun threeOfTwelveThenTwelve() {
        val fs = (1..12).map { file(it, 12) }
        assertTrue("the first one begins", begin(fs[0]))
        assertFalse(begin(fs[1]))
        assertEquals("Mia's phone… 1 of 12", line())
        end(fs[0]); end(fs[1])
        assertEquals("Mia's phone… 3 of 12", line())
        for (f in fs.drop(2)) { begin(f); end(f) }
        assertEquals("Mia's phone… 12 of 12", line())
        assertTrue(n.receiving)
        t += ReceiveNotices.BETWEEN_MS
        val e = n.step(ReceiveNotices.QUIET_MS).single()
        assertEquals(12, e.files)
        assertTrue(e.datesKept)
        assertEquals("12 from Mia's phone", line())
        assertFalse(n.receiving)
        assertTrue("told once", n.step(ReceiveNotices.QUIET_MS).isEmpty())
        n.seen()
        assertEquals("", line())
        val more = file(1, 1, "b2")
        assertTrue(begin(more)); end(more, dateKept = false)
        t += ReceiveNotices.BETWEEN_MS
        assertFalse(n.step(ReceiveNotices.QUIET_MS).single().datesKept)
        assertEquals("1 from Mia's phone", line())
    }

    @Test fun aSenderThatGoesAwayHasStopped() {
        val (a, b) = file(1, 3) to file(2, 3)
        begin(a); end(a); begin(b)
        t += 60 * 60_000
        assertTrue("a big file runs", n.step(ReceiveNotices.QUIET_MS).isEmpty())
        fail(b)
        t += ReceiveNotices.QUIET_MS - 1
        assertTrue(n.step(ReceiveNotices.QUIET_MS).isEmpty())
        t += 1
        assertEquals(1, n.step(ReceiveNotices.QUIET_MS).single().files)
        assertEquals("1 from Mia's phone", line())
        // it comes back with the rest of the same batch
        val again = file(2, 3)
        assertTrue(begin(again)); end(again)
        assertEquals("Mia's phone… 3 of 3", line())
    }

    @Test fun nothingArrivedSaysNothing() {
        val a = file(1, 1)
        begin(a); fail(a)
        t += ReceiveNotices.QUIET_MS
        assertEquals(0, n.step(ReceiveNotices.QUIET_MS).single().files)
        assertEquals("", line())
    }

    @Test fun theSameFileTwiceCountsOnce() {
        val a = file(1, 2)
        begin(a); end(a)
        val again = file(1, 2)
        begin(again); end(again)
        assertEquals("Mia's phone… 2 of 2", line())
        val b = file(2, 2)
        begin(b); end(b)
        t += ReceiveNotices.BETWEEN_MS
        assertEquals(2, n.step(ReceiveNotices.QUIET_MS).single().files)
    }

    @Test fun eachSenderHasALineOfItsOwn() {
        val a = file(1, 1)
        val b = file(1, 1, "b1", "Home PC") // the same batch id by chance
        begin(a); begin(b); end(a)
        t += 1
        end(b)
        t += ReceiveNotices.BETWEEN_MS
        assertEquals(2, n.step(ReceiveNotices.QUIET_MS).size)
        assertEquals("1 from Mia's phone, 1 from Home PC", line())
        n.seen("Mia's phone")
        assertEquals("1 from Home PC", line())
    }

    @Test fun receivedKeepsTheNewestHundred() {
        val f = File(tmp.root, ReceivedStore.FILE)
        val s = ReceivedStore(f)
        for (i in 1..105) s.add(ReceivedItem("f$i", i.toLong(), "Mia's phone", "Download/Ferry", "content://x/$i", i.toLong()))
        s.add(ReceivedItem("f50", 50, "Home PC", "Download/Ferry", "content://x/50", 200)) // the same file again
        s.add(ReceivedItem("a", 1, "", "Download/Ferry", "", 201))
        s.add(ReceivedItem("b", 1, "", "Download/Ferry", "", 202))
        val list = ReceivedStore(f).items.value
        assertEquals(ReceivedStore.MAX, list.size)
        assertEquals(listOf("b", "a", "f50", "f105"), list.take(4).map { it.name })
        assertEquals(1, list.count { it.name == "f50" })
        assertEquals(s.items.value, list)
        f.writeText("{broken")
        assertEquals(emptyList<ReceivedItem>(), ReceivedStore(f).items.value)
    }
}
