package app.ferry.core.reader

import app.ferry.core.epub.EpubPaths

/** What [TocParser] reads of an XML pull parser (the device's own on phone and TV, `EpubXml.events`). */
interface XmlEvents {
    enum class Kind { Start, End, Text, Done }

    /** Goes on to the next tag or text; throws when the text isn't XML. */
    fun next(): Kind
    /** The tag's name without its prefix. */
    val name: String
    val text: String
    /** The attribute [name] (without its prefix) of the tag that has just started. */
    fun attr(name: String): String?
}

/** One line of a book's table of contents: chapter [spine], there at the element [id] (null = its start). */
data class TocEntry(val title: String, val spine: Int, val id: String?, val depth: Int)

/**
 * 2.3 Ph55 (D§8.2): the chapters a book names itself, from `nav.xhtml` (EPUB 3) or `toc.ncx` (EPUB 2). At most
 * [MAX_ENTRIES] entries of [MAX_TITLE] letters; a target outside the book's own chapters is left out. A list that can't
 * be read is an empty one: the reader then says "Chapter 1…n".
 */
object TocParser {
    const val MAX_ENTRIES = 500
    const val MAX_TITLE = 120

    fun nav(x: XmlEvents, path: String, spine: List<String>): List<TocEntry> = guarded(path, spine) { add ->
        var inToc = 0 // depth of tags inside the right <nav>, 0 = outside
        var lists = 0
        var href: String? = null
        val title = StringBuilder()
        while (add.room) {
            when (x.next()) {
                XmlEvents.Kind.Done -> break
                XmlEvents.Kind.Start -> {
                    if (inToc > 0) inToc++
                    else if (x.name == "nav" && (x.attr("type") ?: "toc").split(' ', '\n', '\t').contains("toc")) inToc = 1
                    if (inToc > 0 && x.name == "ol") lists++
                    if (inToc > 0 && x.name == "a") { href = x.attr("href"); title.setLength(0) }
                }
                XmlEvents.Kind.Text -> if (href != null) title.append(x.text)
                XmlEvents.Kind.End -> {
                    if (inToc > 0 && x.name == "ol") lists--
                    if (x.name == "a") { href?.let { add.add(title.toString(), it, lists - 1) }; href = null }
                    if (inToc > 0 && --inToc == 0) break
                }
            }
        }
    }

    fun ncx(x: XmlEvents, path: String, spine: List<String>): List<TocEntry> = guarded(path, spine) { add ->
        var depth = 0
        var inLabel = false
        val title = StringBuilder()
        while (add.room) {
            when (x.next()) {
                XmlEvents.Kind.Done -> break
                XmlEvents.Kind.Start -> when (x.name) {
                    "navPoint" -> { depth++; title.setLength(0) }
                    "navLabel" -> { inLabel = depth > 0; title.setLength(0) }
                    "content" -> if (depth > 0) x.attr("src")?.let { add.add(title.toString(), it, depth - 1) }
                }
                XmlEvents.Kind.Text -> if (inLabel) title.append(x.text)
                XmlEvents.Kind.End -> when (x.name) {
                    "navPoint" -> depth--
                    "navLabel" -> inLabel = false
                }
            }
        }
    }

    private class Adder(path: String, private val spine: List<String>) {
        val out = ArrayList<TocEntry>()
        private val dir = EpubPaths.dirOf(path)
        val room get() = out.size < MAX_ENTRIES

        fun add(title: String, href: String, depth: Int) {
            val t = title.trim().replace(SPACES, " ").take(MAX_TITLE).ifEmpty { return }
            val i = spine.indexOf(EpubPaths.resolve(dir, href) ?: return)
            if (i < 0) return
            val id = EpubPaths.percentDecode(href.substringAfter('#', ""))?.takeIf { it.isNotEmpty() }
            out += TocEntry(t, i, id, depth.coerceIn(0, 5))
        }
    }

    private val SPACES = Regex("\\s+")

    private inline fun guarded(path: String, spine: List<String>, read: (Adder) -> Unit): List<TocEntry> {
        val a = Adder(path, spine)
        return try {
            read(a)
            a.out
        } catch (e: Exception) { // not XML after all: no half list
            emptyList()
        }
    }

    /** The entry the reader is in while it shows chapter [spine] (-1 = before the first). */
    fun current(toc: List<TocEntry>, spine: Int): Int {
        val here = toc.indexOfFirst { it.spine == spine }
        return if (here >= 0) here else toc.indexOfLast { it.spine < spine }
    }
}
