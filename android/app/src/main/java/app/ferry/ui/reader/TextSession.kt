package app.ferry.ui.reader

import android.webkit.WebResourceResponse
import app.ferry.core.reader.TextParts
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

/** 2.3 Ph55 (D§8.2): one open text file; every part is one page of escaped text, nothing else is ever answered. */
class TextSession(override val key: String, file: File, private val name: String) : PagedSource {
    private val text = TextParts.open(file)
    override val title: String get() = name
    override val kind: String get() = PagedSource.TEXT
    override val parts: Int get() = text.count
    private val mono = name.substringAfterLast('.', "").lowercase() in MONO

    override fun path(i: Int) = "text/$i.html"

    override fun check(i: Int) {}

    override fun partOf(url: String): Int? = Regex("^${Regex.escape(ReaderPages.ORIGIN)}text/(\\d{1,6})\\.html([?#].*)?$").find(url)
        ?.groupValues?.get(1)?.toInt()?.takeIf { it in 0 until parts }

    override fun respond(url: String): WebResourceResponse {
        if (!url.startsWith(ReaderPages.ORIGIN)) return ReaderPages.notFound()
        ReaderPages.ownFile(url.removePrefix(ReaderPages.ORIGIN).substringBefore('#').substringBefore('?'))?.let { return it }
        val i = partOf(url) ?: return ReaderPages.notFound()
        val body = try {
            TextParts.escape(text.text(i))
        } catch (e: IOException) { // closed meanwhile
            return ReaderPages.notFound()
        }
        val html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>text</title></head><body><div class=\"ferry-text${if (mono) " ferry-mono" else ""}\">$body</div></body></html>"
        return ReaderPages.ok("text/html", ByteArrayInputStream(ReaderPages.inject(html.toByteArray(), ReaderPages.isPlain(url))))
    }

    override fun close() = text.close()

    companion object {
        val MONO = setOf("log", "csv", "json", "xml")
    }
}
