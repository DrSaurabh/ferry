package app.ferry.core.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3 Ph59 (D3, rule 0): what the view's content policy doesn't reach is taken out of a web page, in any encoding. */
class WebPageTest {
    private val evil = "<html><head><LINK rel=dns-prefetch href=//evil.example><link\nrel='preconnect' href=//evil.example><link/rel=stylesheet>" +
        "<meta HTTP-Equiv=refresh content='0;url=http://evil.example'></head><body><iframe srcdoc='&lt;link rel=dns-prefetch>'>x</iframe><IFRAME src=//evil.example></IFRAME><p>é ü €</p></body></html>"

    private fun quiet(what: String, html: String) {
        for (no in listOf("<link", "<iframe", "</iframe", "http-equiv")) assertFalse("$what: $no in $html", html.contains(no, ignoreCase = true))
        assertTrue("$what: $html", html.contains("<p>é ü €</p>"))
    }

    @Test fun nothingOfItIsLeft() {
        quiet("as text", WebPage.quiet(evil))
        for (c in listOf("UTF-8", "windows-1252", "ISO-2022-KR", "Shift_JIS", "GB18030")) {
            val head = "<!-- charset=$c -->"
            val body = if (c == "UTF-8" || c == "windows-1252" || c == "GB18030") evil else evil.replace("é ü €", "x")
            val out = String(WebPage.ready((head + body).toByteArray(charset(c))), Charsets.UTF_8)
            quiet(c, if (body == evil) out else out.replace("<p>x</p>", "<p>é ü €</p>"))
        }
        quiet("UTF-16LE", String(WebPage.ready("\uFEFF$evil".toByteArray(Charsets.UTF_16LE)), Charsets.UTF_8))
        quiet("UTF-16BE", String(WebPage.ready("\uFEFF$evil".toByteArray(Charsets.UTF_16BE)), Charsets.UTF_8))
        quiet("UTF-8 with its mark", String(WebPage.ready("\uFEFF$evil".toByteArray()), Charsets.UTF_8))
        quiet("Windows-1252, not named", String(WebPage.ready(evil.toByteArray(charset("windows-1252"))), Charsets.UTF_8))
    }

    @Test fun whatIsHarmlessStays() {
        val s = "<title>A</title><style>p { color: red }</style><p onclick=\"x()\">a &lt;link&gt; b</p><img src=\"data:image/png;base64,AA==\"><a href=\"http://x.example\">x</a>"
        assertEquals(s, WebPage.quiet(s))
        assertEquals("<meta  rel=icon><p>x", WebPage.quiet("<link rel=icon><p>x"))
        assertEquals("", String(WebPage.ready(ByteArray(0))))
    }

    /** A page that names an encoding it isn't in, or one nobody knows, is still read. */
    @Test fun strangeNames() {
        assertEquals("é<!-- charset=utf-16 -->", WebPage.decode("é<!-- charset=utf-16 -->".toByteArray()))
        assertEquals("é<!-- charset=no-such -->", WebPage.decode("é<!-- charset=no-such -->".toByteArray()))
        assertEquals("€<!-- charset=iso-8859-1 -->", WebPage.decode("€<!-- charset=iso-8859-1 -->".toByteArray(charset("windows-1252"))))
    }

    @Test fun thePolicyLetsNothingIn() {
        for (p in listOf("default-src 'none'", "sandbox", "form-action 'none'", "base-uri 'none'")) assertTrue(p, WebPage.POLICY.split("; ").contains(p))
        assertFalse(Regex("https?:|\\*|'self'|script-src|allow-").containsMatchIn(WebPage.POLICY))
    }
}
