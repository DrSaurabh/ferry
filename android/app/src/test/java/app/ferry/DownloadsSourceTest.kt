package app.ferry

import app.ferry.core.files.FreeNames
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.FsSort
import app.ferry.share.DownloadsAccess
import app.ferry.share.DownloadsSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** 2.3 Ph48 (rule 0, clauses 6, 10, 11; design §3.3): what others see of `Download`, and that nothing leads out of it. */
class DownloadsSourceTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var dir: File
    private var note: String? = null
    private val source by lazy { DownloadsSource(dir) { note } }

    private fun put(path: String, bytes: ByteArray, day: Long) = File(dir, path).also {
        it.parentFile!!.mkdirs()
        it.writeBytes(bytes)
        check(it.setLastModified(day * 86_400_000L))
    }

    @Before fun tree() {
        dir = File(tmp.root, "storage/Download").apply { mkdirs() }
        put("notes.txt", "hello".toByteArray(), 10)
        put("Report.PDF", ByteArray(5000) { it.toByte() }, 12)
        put("app.apk", ByteArray(3), 11)
        put("Books/b.epub", ByteArray(7), 9)
        put("Books/More/नमस्ते 50%_a.txt", ByteArray(8), 9)
        put(".hidden.txt", ByteArray(1), 1)
        put(".thumbs/x.jpg", ByteArray(1), 1)
        File(tmp.root, "storage/Pictures").mkdirs()
        File(tmp.root, "storage/Pictures/secret.jpg").writeBytes(ByteArray(9))
        Files.createSymbolicLink(File(dir, "link.jpg").toPath(), File(tmp.root, "storage/Pictures/secret.jpg").toPath())
        Files.createSymbolicLink(File(dir, "Pics").toPath(), File(tmp.root, "storage/Pictures").toPath())
        Files.createSymbolicLink(File(dir, "loop").toPath(), dir.toPath())
        Files.createSymbolicLink(File(dir, "inside.txt").toPath(), File(dir, "notes.txt").toPath())
    }

    private fun names(vararg parts: String, sort: FsSort = FsSort.Name) = source.list(parts.toList(), sort, 0, 500).entries.map(FsEntry::name)
    private fun read(vararg parts: String) = source.open(parts.toList()).let { f -> f.source.openAt(0).use { it.readBytes() }.also { assertEquals(f.size, it.size.toLong()) } }
    private fun nowhere(vararg parts: String) {
        try {
            source.open(parts.toList())
            fail("opened ${parts.toList()}")
        } catch (e: FsRefused) {
            assertEquals("404 not_found", "${e.status} ${e.reason}")
        }
    }

    private fun all(): Map<String, String> = tmp.root.walkTopDown().filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }
        .associate { it.path to "${it.length()} ${it.lastModified()} ${FreeNames.sha256(it.inputStream())}" }

    @Test fun foldersAndFilesInOrder() {
        val before = all()
        val l = source.list(emptyList(), FsSort.Name, 0, 500)
        assertEquals(listOf("Books", "app.apk", "notes.txt", "Report.PDF"), l.entries.map { it.name })
        assertEquals(listOf("folder", "apk", "text", "pdf"), l.entries.map { it.kind })
        assertEquals(listOf(0L, 3L, 5L, 5000L), l.entries.map { it.size })
        assertEquals(12 * 86_400_000L, l.entries.last().mtimeMs)
        assertTrue("names are unique here", l.entries.all { it.key == null && !it.thumb })
        assertEquals(4 to listOf("Downloads"), l.total to l.path)
        assertEquals(listOf("Books", "Report.PDF", "app.apk", "notes.txt"), names(sort = FsSort.Date))
        assertEquals(listOf("More", "b.epub"), names("Books"))
        assertEquals(listOf("Downloads", "Books", "More"), source.list(listOf("Books", "More"), FsSort.Name, 0, 500).path)
        val page = source.list(emptyList(), FsSort.Name, 1, 2)
        assertEquals(listOf("app.apk", "notes.txt") to 4, page.entries.map { it.name } to page.total)
        assertEquals(0, source.list(emptyList(), FsSort.Name, 50, 500).entries.size)
        assertArrayEquals(File(dir, "Report.PDF").readBytes(), read("Report.PDF"))
        assertEquals(8, read("Books", "More", "नमस्ते 50%_a.txt").size)
        assertArrayEquals("from the middle", File(dir, "Report.PDF").readBytes().drop(4000).toByteArray(), source.open(listOf("Report.PDF")).source.openAt(4000).use { it.readBytes() })
        assertEquals("looking changes nothing", before, all())
    }

    @Test fun nothingLeadsOut() {
        for (link in listOf("link.jpg", "loop", "inside.txt")) nowhere(link)
        nowhere("Pics", "secret.jpg")
        nowhere("loop", "notes.txt")
        for (up in listOf("..", ".", "", "../Pictures/secret.jpg", "Books/b.epub", "/etc/hosts", "Books/../notes.txt")) nowhere(up)
        nowhere("..", "Pictures", "secret.jpg")
        nowhere("Books", "..", "notes.txt")
        nowhere(".hidden.txt")
        nowhere(".thumbs", "x.jpg")
        nowhere("report.pdf") // not as the list has it
        nowhere("notes.txt", "x")
        nowhere("Books") // a folder isn't a file
        nowhere()
        for (bad in listOf(listOf("Pics"), listOf("loop"), listOf(".thumbs"), listOf(".."), listOf("notes.txt"), listOf("nope"))) try {
            source.list(bad, FsSort.Name, 0, 500)
            fail("listed $bad")
        } catch (e: FsRefused) {
            assertEquals(404, e.status)
        }
    }

    /** Clause 10: found out by opening, not by asking: a listed file that can't be read is an error the server turns into 404. */
    @Test fun aFileThatCannotBeOpened() {
        val f = put("locked.pdf", ByteArray(5), 1)
        f.setReadable(false, false)
        if (f.canRead()) return // the tests run as root
        try {
            source.open(listOf("locked.pdf"))
            fail()
        } catch (e: java.io.IOException) {
            // FsRoutes answers 404 `not_found`
        } finally {
            f.setReadable(true)
        }
    }

    @Test fun theNoteAndTheRefusal() {
        assertNull(source.list(emptyList(), FsSort.Name, 0, 500).note)
        note = "own_files_only"
        assertEquals("own_files_only", source.list(listOf("Books"), FsSort.Name, 0, 500).note)
        note = "no_access"
        val l = source.list(emptyList(), FsSort.Name, 0, 500)
        assertEquals("no_access" to 0, l.note to l.entries.size)
        try {
            source.open(listOf("notes.txt"))
            fail()
        } catch (e: FsRefused) {
            assertEquals("403 no_access", "${e.status} ${e.reason}")
        }
    }

    /** Design §3.4, the table of states. */
    @Test fun whichNoteWhen() {
        for (sdk in 25..28) {
            assertNull(DownloadsAccess.note(sdk, full = true, mayLocate = true))
            assertEquals("no_access", DownloadsAccess.note(sdk, full = false, mayLocate = true))
        }
        for (sdk in 29..36) assertEquals("own_files_only", DownloadsAccess.note(sdk, full = false, mayLocate = false))
        assertNull(DownloadsAccess.note(34, full = true, mayLocate = true))
        assertEquals("no_location", DownloadsAccess.note(34, full = true, mayLocate = false))
        assertEquals("partial", DownloadsAccess.first("no_location", null, "own_files_only", "partial"))
        assertEquals("no_access", DownloadsAccess.first("no_access", "own_files_only"))
        assertNull(DownloadsAccess.first(null, null))
        assertEquals(listOf(false, true), listOf(DownloadsAccess.canAsk(29), DownloadsAccess.canAsk(30)))
    }
}
