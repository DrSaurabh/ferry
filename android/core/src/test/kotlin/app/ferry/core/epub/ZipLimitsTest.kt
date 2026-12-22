package app.ferry.core.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Ph30 (T21, M218(3)): zip limits — declared (entries, total, per entry, ratio) and while inflating (a header that
 * understates the size fails the read; the book's total budget). Also [EpubBook.open] on generated books through
 * `java.util.zip.ZipFile` with a small regex stand-in for the TV's XmlPullParser.
 */
class ZipLimitsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val limits = ZipLimits()

    @Test fun declaredLimits() {
        assertNull(limits.check(listOf(ZipEntryInfo("a", 1000, 400))))
        assertEquals("entries", limits.check(List(10_001) { ZipEntryInfo("e$it", 1, 1) }))
        assertNull(limits.check(List(10_000) { ZipEntryInfo("e$it", 1, 1) }))
        assertEquals("entry_size", limits.check(listOf(ZipEntryInfo("big", 50L * 1024 * 1024 + 1, 50L * 1024 * 1024))))
        assertEquals("total", limits.check(List(7) { ZipEntryInfo("e$it", 45L * 1024 * 1024, 45L * 1024 * 1024) }))
        assertEquals("ratio", limits.check(listOf(ZipEntryInfo("bomb", 10L * 1024 * 1024, 1024))))
        assertNull(limits.check(listOf(ZipEntryInfo("small-zeros", 60_000, 100)))) // small files may compress well
        assertEquals("unknown_size", limits.check(listOf(ZipEntryInfo("x", -1, 10))))
    }

    @Test fun countingStreamStopsAtTheDeclaredSize() {
        val b = limits.budget()
        assertEquals(100, limits.readAll(limits.counting(ByteArrayInputStream(ByteArray(100)), 100, b)).size)
        try {
            limits.readAll(limits.counting(ByteArrayInputStream(ByteArray(101)), 100, b))
            fail("101 bytes from an entry that declared 100")
        } catch (e: ZipLimitException) {
            assertTrue(e.message!!, e.message!!.contains("declared"))
        }
    }

    @Test fun budgetStopsTheBook() {
        val small = ZipLimits(maxTotal = 250)
        val b = small.budget()
        small.readAll(small.counting(ByteArrayInputStream(ByteArray(200)), 200, b))
        try {
            small.readAll(small.counting(ByteArrayInputStream(ByteArray(100)), 100, b))
            fail("budget")
        } catch (e: ZipLimitException) {
            assertTrue(b.usedBytes > 250)
        }
    }

    private fun file(bytes: ByteArray): File = tmp.newFile().apply { writeBytes(bytes) }

    private fun open(bytes: ByteArray): EpubResult = EpubBook.open(ZipFileAccess(file(bytes)), limits, RegexXml)

    @Test fun opensEpub3AndEpub2() {
        for (v in listOf("3.0", "2.0")) {
            val r = open(EpubFixtures.book(v, chapters = 3))
            assertTrue(r.logName, r is EpubResult.Ok)
            val book = (r as EpubResult.Ok).book
            assertEquals("Test book $v", book.title)
            assertEquals(listOf("OEBPS/text/ch1.xhtml", "OEBPS/text/ch2.xhtml", "OEBPS/text/ch3.xhtml"), book.spine)
            assertTrue(String(book.read("OEBPS/text/ch2.xhtml")!!).contains("Chapter 2"))
            assertEquals("text/css", book.mediaType("OEBPS/style.css"))
            book.close()
        }
    }

    @Test fun drmBooksAreLockedFontObfuscationIsNot() {
        val drm = EpubFixtures.book(extra = listOf("META-INF/encryption.xml" to EpubFixtures.encryption("http://www.w3.org/2001/04/xmlenc#aes128-cbc").toByteArray()))
        assertEquals("drm", open(drm).logName)
        val font = EpubFixtures.book(extra = listOf("META-INF/encryption.xml" to EpubFixtures.encryption("http://www.idpf.org/2008/embedding").toByteArray()))
        assertEquals("ok", open(font).logName)
    }

    @Test fun dotDotNamesAreNeverReachable() {
        val r = open(EpubFixtures.book(extra = listOf("../evil.xhtml" to "x".toByteArray(), "/abs.css" to "y".toByteArray())))
        val book = (r as EpubResult.Ok).book
        assertTrue(!book.has("../evil.xhtml") && !book.has("evil.xhtml") && !book.has("/abs.css") && !book.has("abs.css"))
        assertNull(book.stream("../evil.xhtml"))
        book.close()
    }

    @Test fun doctypeIsStrippedBeforeParsing() {
        val r = open(EpubFixtures.book(doctype = true))
        assertEquals("ok", r.logName)
        assertTrue(RegexXml.lastOpf!!.indexOf("ENTITY") < 0)
    }

    @Test fun lyingHeaderFailsTheChapter() {
        val bytes = EpubFixtures.lie(EpubFixtures.book(chapters = 2, paragraphs = 200), "OEBPS/text/ch2.xhtml", 10)
        val book = (open(bytes) as EpubResult.Ok).book
        assertEquals(10, book.declaredSize("OEBPS/text/ch2.xhtml"))
        try {
            val got = book.read("OEBPS/text/ch2.xhtml")!!
            assertTrue("never more than the declared bytes: ${got.size}", got.size <= 10)
        } catch (e: ZipLimitException) {
            // the page fails (M218(3))
        }
        book.close()
    }

    /** B7 (CO215): paging back and forth reads the same chapters again; that never makes a book "too big". */
    @Test fun readingAChapterAgainAndAgainIsNotTooBig() {
        val f = tmp.newFile()
        f.writeBytes(EpubFixtures.book(chapters = 2, paragraphs = 200))
        val total = java.util.zip.ZipFile(f).use { z -> z.entries().asSequence().sumOf { it.size } }
        val r = EpubBook.open(ZipFileAccess(f), ZipLimits(maxTotal = total), RegexXml)
        val book = (r as EpubResult.Ok).book
        val n = book.read("OEBPS/text/ch2.xhtml")!!.size
        repeat(20) { assertEquals(n, book.read("OEBPS/text/ch2.xhtml")!!.size) }
        book.close()
    }

    @Test fun brokenZipAndMissingPartsAreReported() {
        assertEquals("parse_error", open(EpubFixtures.zip(listOf("mimetype" to "application/epub+zip".toByteArray()))).logName)
        try {
            assertEquals("bad_zip", open("not a zip at all".toByteArray()).logName)
        } catch (e: java.util.zip.ZipException) {
            // ZipFile itself refuses (the TV catches this as bad_zip in BookLoader)
        }
        val bomb = EpubFixtures.zip(listOf("mimetype" to "application/epub+zip".toByteArray(), "zeros.bin" to ByteArray(20 * 1024 * 1024)))
        assertEquals("too_big", open(bomb).logName)
    }

    /** A tiny stand-in for the TV's `OpfParser` (good enough for the generated fixtures). */
    object RegexXml : EpubXml {
        var lastOpf: String? = null
        override fun rootfile(container: String) = Regex("""full-path="([^"]+)"""").find(container)?.groupValues?.get(1)
        override fun opf(text: String): OpfDoc? {
            lastOpf = text
            val title = Regex("""<dc:title>([^<]*)</dc:title>""").find(text)?.groupValues?.get(1)
            val manifest = Regex("""<item id="([^"]+)" href="([^"]+)" media-type="([^"]+)"""").findAll(text)
                .associate { it.groupValues[1] to ManifestItem(it.groupValues[2], it.groupValues[3]) }
            val spine = Regex("""<itemref idref="([^"]+)"""").findAll(text).map { it.groupValues[1] }.toList()
            return OpfDoc(title, manifest, spine)
        }
        override fun encryptionAlgorithms(text: String) = Regex("""Algorithm="([^"]+)"""").findAll(text).map { it.groupValues[1] }.toList()
    }
}
