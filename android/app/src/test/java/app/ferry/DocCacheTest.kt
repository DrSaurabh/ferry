package app.ferry

import app.ferry.core.device.DeviceKey
import app.ferry.core.fs.FsLoc
import app.ferry.ui.reader.DocCache
import app.ferry.ui.reader.DocCacheRule
import app.ferry.core.reader.DocRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 2.3 Ph57 (design §9): the phone's copies of the documents looked at last: five, 300 MB together, newest first. */
class DocCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private val den = DeviceKey("aaaaaaaaaaaaaaaa", "Den")
    private fun key(n: Int) = "%064x".format(n)
    private fun doc(n: Int, name: String = "f$n.pdf", size: Long = 3) = DocRef(name, size, 1000L + n, den, true, FsLoc("T", listOf(name)), key = key(n))
    private fun DocCache.add(d: DocRef) = keep(newPart().apply { writeText("x") }, d)

    @Test fun fiveStayTheOldestGoes() {
        val c = DocCache(File(tmp.root, "reading"))
        assertEquals(emptyList<DocRef>(), c.list())
        (1..6).forEach { c.add(doc(it)) }
        assertEquals(listOf(6, 5, 4, 3, 2).map { key(it) }, c.list().map { it.key })
        assertFalse(c.file(doc(1)).exists())
        assertNull(c.find(doc(1)))
        c.put(doc(3)) // opened again
        assertEquals(key(3), c.list().first().key)
        c.add(doc(7))
        assertEquals(listOf(7, 3, 6, 5, 4).map { key(it) }, c.list().map { it.key })
        assertEquals("nothing but the five and the list", 6, c.dir.list()!!.size)
    }

    @Test fun threeHundredMegabytesTogether() {
        val mb = 1024L * 1024
        val stay = DocCacheRule.stay(listOf(doc(1, size = 100 * mb), doc(2, size = 250 * mb), doc(3, size = 150 * mb), doc(4, size = 60 * mb)))
        assertEquals("what doesn't fit goes, smaller older ones may stay", listOf(key(1), key(3)), stay.map { it.key })
        assertEquals("the newest always stays", 1, DocCacheRule.stay(listOf(doc(1, size = 300 * mb), doc(2, size = 1))).size)
    }

    @Test fun foundOnlyAsTheSameFileOfTheSameDevice() {
        val c = DocCache(File(tmp.root, "reading"))
        val d = c.add(doc(1))
        assertEquals(d, c.find(d.copy(key = null)))
        assertNull("changed there", c.find(d.copy(key = null, mtimeMs = 5)))
        assertNull("another size", c.find(d.copy(key = null, size = 4)))
        assertNull("another device", c.find(d.copy(key = null, device = DeviceKey("bbbbbbbbbbbbbbbb", "Den"))))
        assertTrue(c.file(d).delete()) // Android empties the cache whenever it likes
        assertEquals(emptyList<DocRef>(), c.list())
    }

    @Test fun aDamagedListIsNoList() {
        val c = DocCache(File(tmp.root, "reading"))
        c.add(doc(1))
        File(c.dir, "list.json").writeText("[{")
        assertEquals(emptyList<DocRef>(), c.list())
        c.add(doc(2))
        assertEquals(listOf(key(2)), c.list().map { it.key })
        File(c.dir, "list.json").writeText("""[{"name":"x.pdf","size":1,"key":"../../shared_prefs/ferry"}]""")
        assertEquals("only checksums are names", emptyList<DocRef>(), c.list())
    }

    @Test fun whatCannotBeShownIsNotOffered() {
        val c = DocCache(File(tmp.root, "reading"))
        val d = c.add(doc(1))
        c.add(doc(2))
        c.drop(d)
        assertEquals(listOf(key(2)), c.list().map { it.key })
        assertFalse(c.file(d).exists())
    }

    /** A copy on its way isn't swept by another one that is kept meanwhile. */
    @Test fun partsOfOthersStay() {
        val c = DocCache(File(tmp.root, "reading"))
        val part = c.newPart().apply { writeText("half") }
        c.add(doc(1))
        assertTrue(part.exists())
    }
}
