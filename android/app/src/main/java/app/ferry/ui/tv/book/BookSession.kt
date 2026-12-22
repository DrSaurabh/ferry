package app.ferry.ui.tv.book

import android.os.Build
import android.webkit.WebResourceResponse
import app.ferry.core.epub.EpubBook
import app.ferry.core.epub.EpubPaths
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/** A chapter that can't be shown (too big for this TV, or the zip lied about its size): the page fails with a message. */
class PageRefused(val why: String) : IOException(why)

/**
 * Ph30 (design §5.5, M218(4)): one open book and what the WebView may load from it. Only
 * `https://book.ferry.invalid/<entry>` answers (from the zip, through its limits) plus `/ferry/reader.css`; every
 * other URL gets an empty 404. Every answer carries the CSP of M218(4). Spine documents get the reader CSS linked
 * before `</head>` and are served as HTML (forgiving with `&nbsp;` in XHTML).
 */
class BookSession(val key: String, val book: EpubBook, val name: String) : java.io.Closeable {
    val title: String get() = book.title ?: name.removeSuffix(".epub")
    val chapters: Int get() = book.spine.size

    fun chapterUrl(i: Int): String = ORIGIN + encodePath(book.spine[i])

    /** The spine document [i] with the reader CSS; throws [PageRefused] / [IOException]. */
    fun chapterHtml(i: Int): ByteArray = documentHtml(book.spine[i])

    private fun documentHtml(path: String): ByteArray {
        val declared = book.declaredSize(path)
        if (Build.VERSION.SDK_INT < 26 && declared > API25_MAX_PAGE) throw PageRefused("too_big") // M218(2)
        val raw = try {
            book.read(path) ?: throw IOException("no entry")
        } catch (e: app.ferry.core.epub.ZipLimitException) {
            throw PageRefused("lying_size")
        }
        return injectCss(raw)
    }

    /** What the WebView gets for [url] (any thread). */
    fun respond(url: String): WebResourceResponse {
        if (!url.startsWith(ORIGIN)) return notFound()
        val path = EpubPaths.percentDecode(url.removePrefix(ORIGIN).substringBefore('#').substringBefore('?'))?.let { EpubPaths.normalise(it) }
            ?: return notFound()
        if (path == "ferry/reader.css") return ok("text/css", ByteArrayInputStream(READER_CSS.toByteArray()))
        if (!book.has(path)) return notFound()
        return try {
            if (path in book.spine) ok("text/html", ByteArrayInputStream(documentHtml(path)))
            else ok(mimeOf(path), book.stream(path) ?: return notFound())
        } catch (e: IOException) {
            notFound()
        }
    }

    /** A link inside the book → the spine index it opens (null = not a chapter of this book: ignored). */
    fun spineIndexOf(url: String): Int? {
        if (!url.startsWith(ORIGIN)) return null
        val p = EpubPaths.percentDecode(url.removePrefix(ORIGIN).substringBefore('#').substringBefore('?'))?.let { EpubPaths.normalise(it) } ?: return null
        return book.spine.indexOf(p).takeIf { it >= 0 }
    }

    private fun mimeOf(path: String): String = book.mediaType(path)?.takeIf { it.isNotEmpty() } ?: when (path.substringAfterLast('.', "").lowercase()) {
        "css" -> "text/css"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "webp" -> "image/webp"
        "xhtml", "html", "htm" -> "text/html"
        else -> "application/octet-stream"
    }

    override fun close() = book.close()

    companion object {
        const val ORIGIN = "https://book.ferry.invalid/"
        const val CSP = "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'"
        const val API25_MAX_PAGE = 3L * 1024 * 1024

        /** Design §5.5 reader look. */
        const val READER_CSS = "html, body { background: #0E1116 !important; color: #E8EDF4 !important; } " +
            "body { max-width: 36em; margin: 0 auto !important; padding: 27px 48px !important; font: 22px/1.55 serif; } " +
            "a { color: #3DDCFF !important; } img, svg { max-width: 100% !important; height: auto !important; }"

        private val HEADERS = mapOf("Content-Security-Policy" to CSP, "Cache-Control" to "no-store")

        fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", HEADERS, ByteArrayInputStream(ByteArray(0)))

        private fun ok(mime: String, body: InputStream) =
            WebResourceResponse(mime, if (mime.startsWith("text/")) "utf-8" else null, 200, "OK", HEADERS, body)

        fun encodePath(p: String): String = p.split('/').joinToString("/") { android.net.Uri.encode(it) }

        /** `<link>` to the reader CSS just before `</head>` (or at the start when there is none). Bytes kept as they are. */
        fun injectCss(raw: ByteArray): ByteArray {
            val s = String(raw, Charsets.ISO_8859_1)
            val link = "<link rel=\"stylesheet\" type=\"text/css\" href=\"${ORIGIN}ferry/reader.css\"/>"
            val i = s.indexOf("</head>", ignoreCase = true)
            val out = if (i >= 0) s.substring(0, i) + link + s.substring(i) else link + s
            return out.toByteArray(Charsets.ISO_8859_1)
        }
    }
}
