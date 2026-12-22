package app.ferry.core.cast

import app.ferry.core.http.BytesRangeSource
import app.ferry.core.setup.Got
import app.ferry.core.setup.HttpGetter
import app.ferry.core.setup.OkHttpGetter
import app.ferry.core.net.FerryHttp
import app.ferry.core.util.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import kotlin.random.Random

/** Ph32 (M2, S2 phone → TV, B386): the TV keeps a copy only when it hashes to the phone's header; never overwrites. */
class ReceivedFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val bytes = Random(11).nextBytes(120_000)
    private val hex = Hex.encode(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** Answers in turn from [bodies]; each with [hash] as its header. */
    private class Fake(val bodies: List<ByteArray>, val hash: String?, val length: (ByteArray) -> Long = { it.size.toLong() }) : HttpGetter {
        var calls = 0
        override fun get(url: String, accept: String): Got {
            val b = bodies[minOf(calls++, bodies.size - 1)]
            return Got(200, url, ByteArrayInputStream(b), length(b)) { h -> if (h == CastFile.HASH_HEADER) hash else null }
        }
    }

    private fun bad() = bytes.copyOf().also { it[500] = (it[500] + 1).toByte() }

    @Test
    fun verifiedCopyIsKeptUnderAFreeName() {
        val dir = tmp.newFolder("received")
        java.io.File(dir, "manual.pdf").writeText("older")
        val seen = mutableListOf<String>()
        val r = ReceivedFiles.receive(Fake(listOf(bytes), hex), "http://x/c/t/0/manual.pdf", "manual.pdf", dir) { seen += it }
        r as ReceivedFiles.Result.Ok
        assertEquals("manual (2).pdf", r.file.name)
        assertArrayEquals(bytes, r.file.readBytes())
        assertEquals("older", java.io.File(dir, "manual.pdf").readText()) // never overwritten
        assertEquals(listOf("ok"), seen)
        assertEquals(listOf("manual (2).pdf", "manual.pdf"), dir.list()!!.sorted()) // no part file left
    }

    @Test
    fun oneMismatchIsRetriedTwoAreRefused() {
        val dir = tmp.newFolder("r")
        val seen = mutableListOf<String>()
        val once = Fake(listOf(bad(), bytes), hex)
        assertTrue(ReceivedFiles.receive(once, "u", "a.apk", dir) { seen += it } is ReceivedFiles.Result.Ok)
        assertEquals(listOf("mismatch", "retry_ok"), seen)
        seen.clear()
        val twice = Fake(listOf(bad(), bad()), hex)
        assertEquals(ReceivedFiles.Result.Failed("failed"), ReceivedFiles.receive(twice, "u", "b.apk", dir) { seen += it })
        assertEquals(listOf("mismatch", "mismatch", "failed"), seen)
        assertEquals(listOf("a.apk"), dir.list()!!.toList())
    }

    @Test
    fun noHashCutShortOrTooBigKeepsNothing() {
        val dir = tmp.newFolder("r")
        assertEquals(ReceivedFiles.Result.Failed("no_hash"), ReceivedFiles.receive(Fake(listOf(bytes), null), "u", "a.pdf", dir))
        assertEquals(ReceivedFiles.Result.Failed("no_hash"), ReceivedFiles.receive(Fake(listOf(bytes), "trailer"), "u", "a.pdf", dir))
        assertEquals(ReceivedFiles.Result.Failed("offline"), ReceivedFiles.receive(Fake(listOf(bytes), hex) { it.size + 10L }, "u", "a.pdf", dir))
        assertEquals(ReceivedFiles.Result.Failed("too_big"), ReceivedFiles.receive(Fake(listOf(bytes), hex) { ReceivedFiles.MAX_BYTES + 1 }, "u", "a.pdf", dir))
        assertEquals(0, dir.list()!!.size)
    }

    /** B7 (CO205): a full TV is said, not "the phone went away"; nothing is downloaded that can't fit. */
    @Test
    fun aFullTvIsNotALostConnection() {
        val dir = tmp.newFolder("r")
        var read = false
        val get = HttpGetter { url, _ ->
            Got(200, url, object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int): Int { read = true; return super.read(b, off, len) }
            }, bytes.size.toLong()) { hex }
        }
        assertEquals(ReceivedFiles.Result.Failed("disk"), ReceivedFiles.receive(get, "u", "a.pdf", dir, free = { ReceivedFiles.SPARE_BYTES }))
        assertEquals("nothing downloaded", false, read)
        assertTrue(ReceivedFiles.receive(get, "u", "a.pdf", dir, free = { ReceivedFiles.SPARE_BYTES + bytes.size }) is ReceivedFiles.Result.Ok)
        // The part file can't be written: the folder is gone (stands in for a disk that fills up meanwhile).
        val gone = java.io.File(tmp.newFile("file"), "received")
        assertEquals(ReceivedFiles.Result.Failed("disk"), ReceivedFiles.receive(get, "u", "a.pdf", gone, free = { Long.MAX_VALUE }))
    }

    @Test
    fun namesAreCleaned() {
        assertEquals("evil.apk", ReceivedFiles.cleanName("../../evil.apk"))
        assertEquals("x.pdf", ReceivedFiles.cleanName("C:\\Users\\x.pdf"))
        assertEquals("file", ReceivedFiles.cleanName("..."))
        assertEquals("hidden", ReceivedFiles.cleanName(".hidden"))
        assertEquals("ab.txt", ReceivedFiles.cleanName("a\u0000b.txt"))
        val long = ReceivedFiles.cleanName("n".repeat(300) + ".epub")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".epub"))
    }

    /** End to end over loopback: the phone's CastFileServer (hash header) → the TV's copy download. */
    @Test
    fun copyFromThePhonesCastServer() {
        val s = CastFileServer(listOf(CastFile("Sample book.epub", "application/epub+zip", BytesRangeSource(bytes), sha256 = hex)), 0)
        try {
            s.start()
            val dir = tmp.newFolder("tv")
            val r = ReceivedFiles.receive(OkHttpGetter(FerryHttp.newClient(null, "TV")), s.urlFor(0, "127.0.0.1"), "Sample book.epub", dir)
            assertEquals(ReceivedFiles.Result.Ok(java.io.File(dir, "Sample book.epub"), hex), r)
        } finally {
            s.close()
        }
    }

    @Test
    fun fromPhonesListIsNewestFirstWithKinds() {
        val dir = tmp.newFolder("received")
        fun put(n: String, t: Long) = java.io.File(dir, n).apply { writeText(n); setLastModified(t) }
        put("old.pdf", 1_000_000_000_000)
        put("Ferry.apk", 1_000_000_100_000)
        put("Sample book.EPUB", 1_000_000_200_000)
        put("notes.txt", 1_000_000_050_000)
        put(".copy-1.part", 1_000_000_300_000)
        java.io.File(dir, "sub").mkdir()
        val l = ReceivedFiles.list(dir)
        assertEquals(listOf("Sample book.EPUB", "Ferry.apk", "notes.txt", "old.pdf"), l.map { it.file.name })
        assertEquals(listOf("book", "apk", "other", "pdf"), l.map { it.kind })
        assertEquals(emptyList<ReceivedFiles.Entry>(), ReceivedFiles.list(java.io.File(dir, "missing")))
    }
}
