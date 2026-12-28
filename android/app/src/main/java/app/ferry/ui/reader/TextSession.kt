package app.ferry.ui.reader

import android.webkit.WebResourceResponse
import app.ferry.core.reader.Markdown
import app.ferry.core.reader.TextParts
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

/**
 * 2.3 Ph55 (D§8.2): one open text file; every part is one page of escaped text, nothing else is ever answered. Ph59: Markdown up
 * to 5 MB is shown with its headings, lists and so on ([Markdown], which escapes everything first).
 */
class TextSession(override val key: String, file: File, private val name: String) : PagedSource {
    private val text = TextParts.open(file)
    override val title: String get() = name
    override val kind: String get() = PagedSource.TEXT
    override val parts: Int get() = text.count
    private val mono = name.substringAfterLast('.', "").lowercase() in MONO


    /** Markdown: the block of code each part begins in; null = plain text. */
    private val fences: List<Markdown.Fence?>? = if (Markdown.isMarkdown(name) && file.length() <= Markdown.MAX_BYTES) markdown() else null

    private fun markdown(): List<Markdown.Fence?> {
        var open: Markdown.Fence? = null
        return (0 until text.count).map { i -> open.also { open = Markdown.fenceAfter(text.text(i), it) } }
    }

    override fun path(i: Int) = "text/$i.html"

    override fun check(i: Int) {}

    override fun partOf(url: String): Int? = Regex("^${Regex.escape(ReaderPages.ORIGIN)}text/(\\d{1,6})\\.html([?#].*)?$").find(url)
        ?.groupValues?.get(1)?.toInt()?.takeIf { it in 0 until parts }

    override fun respond(url: String): WebResourceResponse {
        if (!url.startsWith(ReaderPages.ORIGIN)) return ReaderPages.notFound()
        ReaderPages.ownFile(url.removePrefix(ReaderPages.ORIGIN).substringBefore('#').substringBefore('?'))?.let { return it }
        val i = partOf(url) ?: return ReaderPages.notFound()
        val body = try {
            if (fences != null) Markdown.html(text.text(i), fences[i])
            else "<div class=\"ferry-text${if (mono) " ferry-mono" else ""}\">${TextParts.escape(text.text(i))}</div>"
        } catch (e: IOException) { // closed meanwhile
            return ReaderPages.notFound()
        }
        val html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>text</title>${if (fences != null) MARKDOWN_STYLE else ""}</head><body>$body</body></html>"
        return ReaderPages.ok("text/html", ByteArrayInputStream(ReaderPages.inject(html.toByteArray(), ReaderPages.isPlain(url))))
    }

    override fun close() = text.close()

    companion object {
        val MONO = setOf("log", "csv", "json", "xml")
        private const val MARKDOWN_STYLE = "<style>ul, ol { margin: 0.6em 0; padding-left: 1.5em; } li > p { margin: 0.3em 0; } " +
            "blockquote { margin: 0.8em 0; padding-left: 1.2em; font-style: italic; } pre, code { font-family: monospace; font-size: 0.85em; } pre code { font-size: 1em; } " +
            "pre { margin: 0.8em 0; padding-left: 1.2em; }</style>"
    }
}
