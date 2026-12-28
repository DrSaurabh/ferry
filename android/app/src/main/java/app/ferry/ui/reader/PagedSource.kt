package app.ferry.ui.reader

import android.webkit.WebResourceResponse
import app.ferry.core.reader.TocEntry
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

/** A part that can't be shown (too big for this device, or the zip lied about its size): the page fails with a message. */
class PageRefused(val why: String) : IOException(why)

/**
 * 2.3 Ph55 (D§8.1): what the paged reader shows — a book ([BookSession]: chapters) or a text file ([TextSession]:
 * parts of 32 KB). The WebView loads it only through [respond], under the made-up address [ReaderPages.ORIGIN].
 */
interface PagedSource : Closeable {
    /** SHA-256 of the file: the key of the reading place. */
    val key: String
    val title: String
    /** [BOOK] or [TEXT] (log, footer). */
    val kind: String
    val parts: Int
    /** The chapters the book names (empty: "Chapter 1…n"; a text file has none). */
    val toc: List<TocEntry> get() = emptyList()

    /** The path of part [i] under [ReaderPages.ORIGIN], encoded. */
    fun path(i: Int): String

    /** Throws [PageRefused] / [IOException] when part [i] can't be shown (any thread but the main one). */
    fun check(i: Int)

    /** What the WebView gets for [url] (any thread): this document's own files, else an empty 404. */
    fun respond(url: String): WebResourceResponse

    /** A link inside the document: the part it opens, null = not of this document (ignored). */
    fun partOf(url: String): Int?

    companion object {
        const val BOOK = "book"
        const val TEXT = "text"
    }
}

/**
 * The page every part is made into (D§8.2): Ferry's CSS last in `head`, stronger than the book's own; columns of
 * exactly the text area; a policy that lets nothing in but the document's own pictures and styles.
 */
object ReaderPages {
    const val ORIGIN = "https://book.ferry.invalid/"
    const val CSP = "default-src 'none'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'none'; form-action 'none'; base-uri 'none'"

    /** Query flag: without columns (a chapter beyond the page limit of an old WebView), scrolled as in 2.2. */
    const val PLAIN = "plain"

    private const val VIEWPORT = "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,minimum-scale=1,maximum-scale=1\"/>"

    /** Proven in WebViews 52 to 133 (`v2.3-03p`); `:not(#ferry)` only makes our rules win over the book's. */
    private const val PAGE = "html:not(#ferry) { margin: 0 !important; padding: 0 !important; height: 100% !important; font-size: 22px !important; background: #0E1116 !important; direction: ltr !important; }\n" +
        "body:not(#ferry) { margin: 0 !important; padding: 0 !important; border: 0 !important; box-sizing: border-box !important; position: static !important; float: none !important; display: block !important;\n" +
        " width: 100vw !important; max-width: none !important; min-width: 0 !important; min-height: 0 !important; max-height: none !important;\n" +
        " overflow: visible !important; direction: ltr !important; color: #E8EDF4 !important; background: transparent !important; transform: none !important; }\n"
    private const val COLUMNS = "body:not(#ferry) { height: 100vh !important;\n" +
        " -webkit-column-width: 100vw !important; column-width: 100vw !important; -webkit-column-count: auto !important; column-count: auto !important;\n" +
        " -webkit-column-gap: 48px !important; column-gap: 48px !important; -webkit-column-fill: auto !important; column-fill: auto !important; }\n" +
        "body:not(#ferry)::after { content: '' !important; display: block !important; margin: 0 !important; padding: 0 !important;\n" +
        " -webkit-column-break-before: always !important; break-before: column !important; height: 1px !important; }\n"
    private const val SCROLLED = "body:not(#ferry) { height: auto !important; overflow-x: hidden !important; -webkit-column-width: auto !important; column-width: auto !important; -webkit-column-count: auto !important; column-count: auto !important; }\n"
    private const val TEXT = "body { font: 22px/1.55 serif; orphans: 1; widows: 1; overflow-wrap: break-word; word-break: break-word; }\n" +
        "body * { max-width: 100% !important; box-sizing: border-box; position: static !important; color: inherit !important; background-color: transparent !important; }\n" +
        "body p, body div, body li, body blockquote, body td, body th, body dd, body dt, body section, body article { line-height: inherit !important; }\n" +
        "body div, body section, body article, body main, body p, body blockquote, body ul, body ol, body li, body table, body pre, body figure {\n" +
        " height: auto !important; max-height: none !important; min-height: 0 !important; overflow: visible !important; min-width: 0 !important;\n" +
        " -webkit-column-count: auto !important; column-count: auto !important; -webkit-column-width: auto !important; column-width: auto !important; }\n" +
        "h1, h2, h3, h4, h5, h6 { line-height: 1.25 !important; break-after: avoid; -webkit-column-break-after: avoid; break-inside: avoid; -webkit-column-break-inside: avoid; }\n" +
        "img, svg, video { max-width: 100% !important; max-height: 88vh !important; height: auto !important; object-fit: contain; break-inside: avoid; -webkit-column-break-inside: avoid; }\n" +
        "video, audio, iframe, embed { display: none !important; }\n" + // never loaded (CSP): no empty boxes (B629)
        "pre, code { white-space: pre-wrap !important; }\n" +
        "tr { break-inside: avoid; -webkit-column-break-inside: avoid; }\n" +
        "a[href] { color: #3DDCFF !important; }\n" + // not the anchors of page numbers and notes
        "body img { background-color: #FFFFFF !important; }\n" + // black line art with a see-through background
        "html, body, body * { -webkit-writing-mode: horizontal-tb !important; writing-mode: horizontal-tb !important; }\n" +
        ".ferry-text { white-space: pre-wrap; tab-size: 4; } .ferry-mono { font-family: monospace; font-size: 18px; }\n"

    /** Pages of a right-to-left book run left to right all the same, its text doesn't. */
    private const val RTL = "body > * { direction: rtl !important; }\n"

    fun css(plain: Boolean, rtl: Boolean): String = PAGE + TEXT + (if (plain) SCROLLED else COLUMNS) + if (rtl) RTL else ""

    /** The answer for the reader's own style sheet, or null = [path] is something of the document. */
    fun ownFile(path: String): WebResourceResponse? = when (path) {
        "ferry/reader.css" -> css(plain = false, rtl = false)
        "ferry/reader-rtl.css" -> css(plain = false, rtl = true)
        "ferry/plain.css" -> css(plain = true, rtl = false)
        "ferry/plain-rtl.css" -> css(plain = true, rtl = true)
        else -> null
    }?.let { ok("text/css", ByteArrayInputStream(it.toByteArray())) }

    private val RTL_MARK = Regex("""<(html|body)\b[^>]*\b(dir\s*=\s*["']?rtl|(xml:)?lang\s*=\s*["']?(ar|he|iw|fa|ur|yi)\b)""", RegexOption.IGNORE_CASE)
    private val CLOSES_ITSELF = Regex("""<([A-Za-z][\w:.-]*)((?:\s[^<>]*)?)/>""")
    private val EMPTY_TAGS = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")

    /** Our lines just before `</head>` (at the start when there is none), after everything of the book's own; its bytes stay. */
    fun inject(raw: ByteArray, plain: Boolean): ByteArray {
        // XHTML is shown as HTML, where only a few tags may close themselves: an empty <title/> or <script/> would swallow the
        // whole chapter there, an <a id=""/> would stay open to its end (CO302).
        val s = CLOSES_ITSELF.replace(String(raw, Charsets.ISO_8859_1)) { m ->
            val (tag, rest) = m.destructured
            if (tag.lowercase() in EMPTY_TAGS) m.value else "<$tag$rest></$tag>"
        }
        val rtl = RTL_MARK.containsMatchIn(s.take(8_192))
        val css = "ferry/" + (if (plain) "plain" else "reader") + (if (rtl) "-rtl" else "") + ".css"
        val ours = "$VIEWPORT<link rel=\"stylesheet\" type=\"text/css\" href=\"$ORIGIN$css\"/>"
        val i = s.indexOf("</head>", ignoreCase = true)
        return (if (i >= 0) s.substring(0, i) + ours + s.substring(i) else ours + s).toByteArray(Charsets.ISO_8859_1)
    }

    fun isPlain(url: String): Boolean = url.substringBefore('#').substringAfter('?', "").split('&').contains(PLAIN)

    private val HEADERS = mapOf("Content-Security-Policy" to CSP, "Cache-Control" to "no-store")

    fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", HEADERS, ByteArrayInputStream(ByteArray(0)))

    fun ok(mime: String, body: InputStream) =
        WebResourceResponse(mime, if (mime.startsWith("text/")) "utf-8" else null, 200, "OK", HEADERS, body)
}
