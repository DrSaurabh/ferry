package app.ferry.ui.reader

import android.util.Xml
import app.ferry.core.epub.EpubXml
import app.ferry.core.epub.ManifestItem
import app.ferry.core.epub.OpfDoc
import app.ferry.core.reader.XmlEvents
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/**
 * Ph30 (design §5.5): the XML parts of an EPUB with the platform `XmlPullParser` — namespace-aware,
 * `FEATURE_PROCESS_DOCDECL` off; the text it gets has any DOCTYPE removed already (`XmlText`), so no entity is ever
 * declared or resolved. Any parser error = null (the book is refused with `parse_error`).
 */
object OpfParser : EpubXml {
    private fun parser(text: String): XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        try {
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        } catch (_: Exception) { // some parsers only know the default (off)
        }
        setInput(StringReader(text))
    }

    private inline fun <T> guarded(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        null
    }

    override fun rootfile(container: String): String? = guarded {
        val p = parser(container)
        var found: String? = null
        while (found == null && p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "rootfile") found = p.getAttributeValue(null, "full-path")
        }
        found
    }

    override fun opf(text: String): OpfDoc? = guarded {
        val p = parser(text)
        var title: String? = null
        val manifest = LinkedHashMap<String, ManifestItem>()
        val spine = ArrayList<String>()
        var tocId: String? = null
        var inTitle = false
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "title" -> if (title == null) inTitle = true
                    "item" -> {
                        val id = p.getAttributeValue(null, "id")
                        val href = p.getAttributeValue(null, "href")
                        if (id != null && href != null) manifest[id] = ManifestItem(href, p.getAttributeValue(null, "media-type") ?: "", p.getAttributeValue(null, "properties") ?: "")
                    }
                    "spine" -> tocId = p.getAttributeValue(null, "toc")
                    "itemref" -> p.getAttributeValue(null, "idref")?.let { spine += it }
                }
                XmlPullParser.TEXT -> if (inTitle) title = (title ?: "") + p.text
                XmlPullParser.END_TAG -> if (p.name == "title") inTitle = false
            }
        }
        OpfDoc(title, manifest, spine, tocId)
    }

    override fun encryptionAlgorithms(text: String): List<String>? = guarded {
        val p = parser(text)
        val out = ArrayList<String>()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "EncryptionMethod") out += (p.getAttributeValue(null, "Algorithm") ?: "")
        }
        out
    }

    /** The table of contents, tag by tag (2.3 Ph55); the rules are in `TocParser`. */
    override fun events(text: String): XmlEvents? = guarded {
        val p = parser(text)
        object : XmlEvents {
            override fun next(): XmlEvents.Kind = when (p.next()) {
                XmlPullParser.END_DOCUMENT -> XmlEvents.Kind.Done
                XmlPullParser.START_TAG -> XmlEvents.Kind.Start
                XmlPullParser.END_TAG -> XmlEvents.Kind.End
                else -> XmlEvents.Kind.Text
            }
            override val name: String get() = p.name ?: ""
            override val text: String get() = p.text ?: ""
            override fun attr(name: String): String? =
                (0 until p.attributeCount).firstOrNull { p.getAttributeName(it) == name }?.let { p.getAttributeValue(it) }
        }
    }
}
