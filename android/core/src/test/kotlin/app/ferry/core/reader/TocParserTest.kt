package app.ferry.core.reader

import app.ferry.core.epub.EpubBook
import app.ferry.core.epub.EpubFixtures
import app.ferry.core.epub.EpubResult
import app.ferry.core.epub.EpubXml
import app.ferry.core.epub.ManifestItem
import app.ferry.core.epub.OpfDoc
import app.ferry.core.epub.ZipFileAccess
import app.ferry.core.epub.ZipLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.StringReader
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants

/** 2.3 Ph55 (D§8.2): the chapter list of a book. The XML comes through the JDK's reader here, on a device through Android's. */
class TocParserTest {
    @get:Rule val tmp = TemporaryFolder()

    private val spine = listOf("OEBPS/text/ch1.xhtml", "OEBPS/text/ch2.xhtml", "OEBPS/text/ch 3.xhtml")

    private fun nav(body: String) = TocParser.nav(StaxEvents("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>x</title></head><body>$body</body></html>"""), "OEBPS/nav.xhtml", spine)
    private fun ncx(points: String) = TocParser.ncx(StaxEvents("""<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><docTitle><text>Book</text></docTitle><navMap>$points</navMap></ncx>"""), "OEBPS/toc.ncx", spine)

    @Test fun navWithLevelsAndTargetsInsideAChapter() {
        val t = nav(
            """<nav epub:type="landmarks"><ol><li><a href="text/ch1.xhtml">Cover</a></li></ol></nav>
               <nav epub:type="toc" id="toc"><h1>Contents</h1><ol>
                 <li><a href="text/ch1.xhtml">  The
                     <i>first</i>  chapter </a>
                   <ol><li><a href="text/ch1.xhtml#s%C3%A92">Section</a></li></ol></li>
                 <li><span>Part two</span><ol><li><a href="./text/ch%203.xhtml#a">Third</a></li></ol></li>
               </ol></nav>""",
        )
        assertEquals(
            listOf(TocEntry("The first chapter", 0, null, 0), TocEntry("Section", 0, "sé2", 1), TocEntry("Third", 2, "a", 1)), t,
        )
    }

    @Test fun ncxWithLevels() {
        val t = ncx(
            """<navPoint id="a"><navLabel><text>One</text></navLabel><content src="text/ch1.xhtml"/>
                 <navPoint id="b"><navLabel><text>One b</text></navLabel><content src="text/ch1.xhtml#b"/></navPoint></navPoint>
               <navPoint id="c"><navLabel><text>Two</text></navLabel><content src="text/ch2.xhtml"/></navPoint>""",
        )
        assertEquals(listOf(TocEntry("One", 0, null, 0), TocEntry("One b", 0, "b", 1), TocEntry("Two", 1, null, 0)), t)
    }

    @Test fun targetsOutsideTheBookAreLeftOut() {
        val bad = listOf("https://example.com/text/ch1.xhtml", "../../etc/passwd", "file:///sdcard/x", "/text/ch1.xhtml", "javascript:alert(1)", "style.css", "text/none.xhtml", "", "#x")
        assertEquals(emptyList<TocEntry>(), nav("<nav><ol>" + bad.joinToString("") { """<li><a href="$it">Bad</a></li>""" } + "</ol></nav>"))
        assertEquals(emptyList<TocEntry>(), ncx(bad.joinToString("") { """<navPoint><navLabel><text>Bad</text></navLabel><content src="$it"/></navPoint>""" }))
    }

    @Test fun tooMuchIsCut() {
        val t = nav("<nav><ol>" + (1..700).joinToString("") { """<li><a href="text/ch2.xhtml#p$it">${"n".repeat(300)}</a></li>""" } + "</ol></nav>")
        assertEquals(500, t.size)
        assertTrue(t.all { it.title.length == 120 })
    }

    @Test fun brokenXmlIsNoList() {
        assertEquals(emptyList<TocEntry>(), TocParser.nav(StaxEvents("<nav><ol><li><a href=\"text/ch1.xhtml\">A</a></ol>"), "OEBPS/nav.xhtml", spine))
        assertEquals(emptyList<TocEntry>(), TocParser.ncx(StaxEvents("not xml"), "OEBPS/toc.ncx", spine))
    }

    @Test fun theEntryTheReaderIsIn() {
        val t = listOf(TocEntry("a", 1, null, 0), TocEntry("a2", 1, "x", 1), TocEntry("b", 4, null, 0))
        assertEquals(listOf(-1, 0, 1, 1, 2, 2), (0..5).map { TocParser.current(t, it) })
    }

    private fun open(opf: String, extra: List<Pair<String, ByteArray>>): EpubBook {
        val f = tmp.newFile().apply {
            writeBytes(EpubFixtures.zip(listOf(
                "mimetype" to "application/epub+zip".toByteArray(), "META-INF/container.xml" to EpubFixtures.CONTAINER.toByteArray(),
                "OEBPS/content.opf" to opf.toByteArray(),
                "OEBPS/text/ch1.xhtml" to EpubFixtures.chapter("One", 3).toByteArray(), "OEBPS/text/ch2.xhtml" to EpubFixtures.chapter("Two", 3).toByteArray(),
            ) + extra))
        }
        return (EpubBook.open(ZipFileAccess(f), ZipLimits(), StaxXml) as EpubResult.Ok).book
    }

    private fun opf(items: String, spineAttr: String = "") = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata/><manifest>
        <item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>$items</manifest>
        <spine$spineAttr><itemref idref="c1"/><itemref idref="c2"/></spine></package>"""

    private val navFile = "OEBPS/nav.xhtml" to """<!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="text/ch2.xhtml">From&nbsp;nav</a></li></ol></nav></body></html>""".toByteArray()
    private val ncxFile = "OEBPS/toc.ncx" to """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap><navPoint><navLabel><text>From ncx</text></navLabel><content src="text/ch1.xhtml"/></navPoint></navMap></ncx>""".toByteArray()
    private val navItem = """<item id="n" href="nav.xhtml" media-type="application/xhtml+xml" properties="scripted nav"/>"""
    private val ncxItem = """<item id="x" href="toc.ncx" media-type="application/x-dtbncx+xml"/>"""

    @Test fun theBookSaysWhereItsListIs() {
        open(opf(navItem + ncxItem, " toc=\"x\""), listOf(navFile, ncxFile)).use { assertEquals(listOf(TocEntry("From nav", 1, null, 0)), it.toc) }
        open(opf(ncxItem, " toc=\"x\""), listOf(ncxFile)).use { assertEquals(listOf(TocEntry("From ncx", 0, null, 0)), it.toc) }
        open(opf(navItem + ncxItem), listOf("OEBPS/nav.xhtml" to "<html><p></html>".toByteArray(), ncxFile)).use { assertEquals("From ncx", it.toc.single().title) }
        open(opf(navItem), emptyList()).use { assertTrue(it.toc.isEmpty()) } // named but missing: the book opens all the same
        open(opf(""), emptyList()).use { assertTrue(it.toc.isEmpty()) }
    }

    /** The JDK's pull parser in the place of Android's; like there, no DOCTYPE ever reaches it. */
    private class StaxEvents(text: String) : XmlEvents {
        private val r = XMLInputFactory.newInstance().apply {
            setProperty(XMLInputFactory.SUPPORT_DTD, false)
            setProperty(XMLInputFactory.IS_COALESCING, true)
        }.createXMLStreamReader(StringReader(text))

        override fun next(): XmlEvents.Kind {
            while (true) when (r.next()) {
                XMLStreamConstants.START_ELEMENT -> return XmlEvents.Kind.Start
                XMLStreamConstants.END_ELEMENT -> return XmlEvents.Kind.End
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.SPACE -> return XmlEvents.Kind.Text
                XMLStreamConstants.END_DOCUMENT -> return XmlEvents.Kind.Done
            }
        }
        override val name: String get() = r.localName
        override val text: String get() = r.text
        override fun attr(name: String): String? = (0 until r.attributeCount).firstOrNull { r.getAttributeLocalName(it) == name }?.let { r.getAttributeValue(it) }
    }

    private object StaxXml : EpubXml {
        override fun rootfile(container: String) = "OEBPS/content.opf"
        override fun encryptionAlgorithms(text: String) = emptyList<String>()
        override fun events(text: String): XmlEvents = StaxEvents(text)
        override fun opf(text: String): OpfDoc {
            val e = StaxEvents(text)
            val m = LinkedHashMap<String, ManifestItem>()
            val spine = ArrayList<String>()
            var toc: String? = null
            while (true) when (e.next()) {
                XmlEvents.Kind.Done -> return OpfDoc(null, m, spine, toc)
                XmlEvents.Kind.Start -> when (e.name) {
                    "item" -> m[e.attr("id")!!] = ManifestItem(e.attr("href")!!, e.attr("media-type")!!, e.attr("properties") ?: "")
                    "spine" -> toc = e.attr("toc")
                    "itemref" -> spine += e.attr("idref")!!
                }
                else -> {}
            }
        }
    }
}
