package app.ferry.core.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ph30 (T21, design §5.5): entry names and hrefs of a book never leave it. */
class EpubPathsTest {
    @Test fun normaliseKeepsPlainNames() {
        assertEquals("OEBPS/text/ch1.xhtml", EpubPaths.normalise("OEBPS/text/ch1.xhtml"))
        assertEquals("mimetype", EpubPaths.normalise("mimetype"))
        assertEquals("a b/ü.css", EpubPaths.normalise("a b/ü.css"))
    }

    @Test fun normaliseRefusesEscapes() {
        for (bad in listOf("../evil.xhtml", "a/../../b", "/etc/passwd", "a\\b.xhtml", "C:/x", "a//b", "./a", "a/./b", "folder/", "", "a\u0000b")) {
            assertNull(bad, EpubPaths.normalise(bad))
        }
    }

    @Test fun resolveRelativeHrefs() {
        assertEquals("OEBPS/text/ch1.xhtml", EpubPaths.resolve("OEBPS/", "text/ch1.xhtml"))
        assertEquals("OEBPS/style.css", EpubPaths.resolve("OEBPS/text/", "../style.css"))
        assertEquals("OEBPS/text/ch 2.xhtml", EpubPaths.resolve("OEBPS/text/", "ch%202.xhtml#p3"))
        assertEquals("content.opf", EpubPaths.resolve("", "content.opf"))
    }

    @Test fun resolveRefusesOutsideAndAbsolute() {
        assertNull(EpubPaths.resolve("OEBPS/", "../../x.xhtml"))
        assertNull(EpubPaths.resolve("", "../x.xhtml"))
        assertNull(EpubPaths.resolve("OEBPS/", "/abs.xhtml"))
        assertNull(EpubPaths.resolve("OEBPS/", "https://example.invalid/x.css"))
        assertNull(EpubPaths.resolve("OEBPS/", "file:///sdcard/x"))
        assertNull(EpubPaths.resolve("OEBPS/", "data:image/png;base64,AAAA"))
        assertNull(EpubPaths.resolve("OEBPS/", "%zz.css"))
        assertNull(EpubPaths.resolve("OEBPS/", "a%5cb.css")) // decoded backslash
        assertNull(EpubPaths.resolve("OEBPS/", "#only-fragment"))
    }

    @Test fun dirOf() {
        assertEquals("OEBPS/", EpubPaths.dirOf("OEBPS/content.opf"))
        assertEquals("", EpubPaths.dirOf("content.opf"))
    }

    @Test fun stripDoctypeRemovesInternalSubset() {
        val s = XmlText.stripDoctype("""<?xml version="1.0"?><!DOCTYPE p [<!ENTITY a "x>y"><!ENTITY b "&a;&a;">]><p>&b;</p>""")
        assertEquals("""<?xml version="1.0"?><p>&b;</p>""", s)
        assertFalse(s.contains("ENTITY"))
        assertEquals("<a/>", XmlText.stripDoctype("<a/>"))
        assertEquals("<x/>", XmlText.stripDoctype("""<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd"><x/>"""))
        assertTrue(XmlText.stripDoctype("<a/><!DOCTYPE never [ ").startsWith("<a/>"))
    }

    @Test fun drmIsAnyNonFontAlgorithm() {
        assertFalse(EpubBook.isDrm(listOf("http://www.idpf.org/2008/embedding")))
        assertFalse(EpubBook.isDrm(listOf("http://ns.adobe.com/pdf/enc#RC")))
        assertFalse(EpubBook.isDrm(emptyList()))
        assertTrue(EpubBook.isDrm(listOf("http://www.idpf.org/2008/embedding", "http://www.w3.org/2001/04/xmlenc#aes128-cbc")))
    }
}
