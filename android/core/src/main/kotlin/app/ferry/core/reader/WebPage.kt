package app.ferry.core.reader

import java.nio.charset.Charset

/**
 * 2.3 Ph59 (D3, design §9, rule 0): a saved web page made ready for the phone's locked WebView. The view runs no script and gets
 * nothing but this one text; what is taken out here are the things a content policy doesn't reach: `link` (looks up addresses),
 * `iframe` (a page inside the page) and `http-equiv` (goes on to another page by itself). It is decoded here, so what is
 * searched is exactly what the view reads, whatever encoding the file claims.
 */
object WebPage {
    /** Above it a page is shown as text (design §9). */
    const val MAX_BYTES = 10L * 1024 * 1024

    /** Nothing but what is written in the page itself: its own styles, and pictures and fonts that are inside it. No script, form or frame. */
    const val POLICY = "default-src 'none'; img-src data:; font-src data:; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'; frame-src 'none'; sandbox"

    private val LINK = Regex("<link", RegexOption.IGNORE_CASE)
    private val FRAME = Regex("<(/?)iframe", RegexOption.IGNORE_CASE)
    private val EQUIV = Regex("http-equiv", RegexOption.IGNORE_CASE)

    /** The page as UTF-8, to be served as UTF-8. */
    fun ready(file: ByteArray): ByteArray = quiet(decode(file)).toByteArray(Charsets.UTF_8)

    fun quiet(html: String): String {
        val a = LINK.replace(html, "<meta ") // stands in `head` and has no end, as `link`
        val b = FRAME.replace(a) { "<${it.groupValues[1]}x-frame" }
        return EQUIV.replace(b, "http\u2011equiv") // reads the same where it is only text
    }

    private val CHARSET = Regex("charset\\s{0,20}=\\s{0,20}[\"']?\\s{0,20}([A-Za-z0-9_:.-]{1,40})", RegexOption.IGNORE_CASE)

    /** As browsers do: the file's mark, then the encoding it names near its start, else UTF-8 if it is that, else Windows-1252. */
    fun decode(b: ByteArray): String {
        fun at(i: Int) = b.getOrNull(i)?.let { it.toInt() and 0xFF } ?: -1
        return when {
            at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> String(b, 3, b.size - 3, Charsets.UTF_8)
            at(0) == 0xFF && at(1) == 0xFE -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
            at(0) == 0xFE && at(1) == 0xFF -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
            else -> String(b, named(b) ?: if (Utf8Check().all(b.inputStream())) Charsets.UTF_8 else WESTERN)
        }
    }

    private fun named(b: ByteArray): Charset? {
        val name = CHARSET.find(String(b, 0, minOf(b.size, 2048), Charsets.ISO_8859_1))?.groupValues?.get(1)?.lowercase() ?: return null
        return when {
            name.startsWith("utf-16") || name.startsWith("utf-32") -> Charsets.UTF_8 // it was readable here, so it isn't
            name == "iso-8859-1" || name == "us-ascii" || name == "latin1" -> WESTERN
            else -> try { Charset.forName(name) } catch (e: IllegalArgumentException) { null }
        }
    }

    private val WESTERN: Charset = Charset.forName("windows-1252")
}
