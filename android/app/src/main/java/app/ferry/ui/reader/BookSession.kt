package app.ferry.ui.reader

import android.os.Build
import android.webkit.WebResourceResponse
import app.ferry.core.epub.EpubBook
import app.ferry.core.epub.EpubPaths
import app.ferry.core.reader.TocEntry
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * Ph30 (design §5.5, M218(4)): one open book and what the WebView may load from it. Only
 * `https://book.ferry.invalid/<entry>` answers (from the zip, through its limits) plus the reader's own style sheets; every
 * other URL gets an empty 404. Every answer carries the content policy of [ReaderPages]. Spine documents get the reader
 * CSS linked before `</head>` and are served as HTML (forgiving with `&nbsp;` in XHTML).
 */
class BookSession(override val key: String, val book: EpubBook, val name: String) : PagedSource {
    override val title: String get() = book.title ?: name.removeSuffix(".epub")
    override val kind: String get() = PagedSource.BOOK
    override val parts: Int get() = book.spine.size
    override val toc: List<TocEntry> get() = book.toc

    override fun path(i: Int): String = encodePath(book.spine[i])

    fun chapterUrl(i: Int): String = ReaderPages.ORIGIN + path(i)

    /** The spine document [i] as the WebView gets it; throws [PageRefused] / [IOException]. */
    fun chapterHtml(i: Int, plain: Boolean = false): ByteArray = documentHtml(book.spine[i], plain)

    override fun check(i: Int) { chapterHtml(i) }

    private fun documentHtml(path: String, plain: Boolean): ByteArray {
        val declared = book.declaredSize(path)
        if (Build.VERSION.SDK_INT < 26 && declared > API25_MAX_PAGE) throw PageRefused("too_big") // M218(2)
        val raw = try {
            book.read(path) ?: throw IOException("no entry")
        } catch (e: app.ferry.core.epub.ZipLimitException) {
            throw PageRefused("lying_size")
        }
        return ReaderPages.inject(raw, plain)
    }

    override fun respond(url: String): WebResourceResponse {
        if (!url.startsWith(ReaderPages.ORIGIN)) return ReaderPages.notFound()
        val path = EpubPaths.percentDecode(url.removePrefix(ReaderPages.ORIGIN).substringBefore('#').substringBefore('?'))?.let { EpubPaths.normalise(it) }
            ?: return ReaderPages.notFound()
        ReaderPages.ownFile(path)?.let { return it }
        if (!book.has(path)) return ReaderPages.notFound()
        return try {
            if (path in book.spine) ReaderPages.ok("text/html", ByteArrayInputStream(documentHtml(path, ReaderPages.isPlain(url))))
            else ReaderPages.ok(mimeOf(path), book.stream(path) ?: return ReaderPages.notFound())
        } catch (e: IOException) {
            ReaderPages.notFound()
        }
    }

    override fun partOf(url: String): Int? {
        if (!url.startsWith(ReaderPages.ORIGIN)) return null
        val p = EpubPaths.percentDecode(url.removePrefix(ReaderPages.ORIGIN).substringBefore('#').substringBefore('?'))?.let { EpubPaths.normalise(it) } ?: return null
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
        const val API25_MAX_PAGE = 3L * 1024 * 1024

        fun encodePath(p: String): String = p.split('/').joinToString("/") { android.net.Uri.encode(it) }
    }
}
