package app.ferry.core.epub

import java.io.IOException
import java.io.InputStream

/** A zip as the book sees it: the central directory's entries and a stream per raw entry name (`java.util.zip.ZipFile` on the TV). */
interface ZipAccess : java.io.Closeable {
    val entries: List<ZipEntryInfo>
    fun open(rawName: String): InputStream
}

/** One OPF manifest item. */
data class ManifestItem(val href: String, val mediaType: String)

/** What the OPF says (title, manifest id → item, spine idrefs in reading order). */
data class OpfDoc(val title: String?, val manifest: Map<String, ManifestItem>, val spine: List<String>)

/**
 * The XML parts of opening a book, done on the TV with the platform `XmlPullParser` (`ui/tv/book/OpfParser.kt`,
 * namespace-aware, DOCTYPE never processed). Each gets text with any DOCTYPE already removed ([XmlText]); null = not
 * parseable.
 */
interface EpubXml {
    /** `META-INF/container.xml` → the first rootfile's `full-path`. */
    fun rootfile(container: String): String?
    fun opf(text: String): OpfDoc?
    /** `META-INF/encryption.xml` → the `Algorithm` of every `EncryptionMethod`. */
    fun encryptionAlgorithms(text: String): List<String>?
}

sealed interface EpubResult {
    class Ok(val book: EpubBook) : EpubResult
    object Drm : EpubResult
    class TooBig(val why: String) : EpubResult
    class BadZip(val why: String) : EpubResult
    class ParseError(val why: String) : EpubResult

    /** `book event=open result=` (M218(5)). */
    val logName: String
        get() = when (this) {
            is Ok -> "ok"
            Drm -> "drm"
            is TooBig -> "too_big"
            is BadZip -> "bad_zip"
            is ParseError -> "parse_error"
        }
}

/**
 * Ph30 (T21, design §5.5, M218): an open EPUB, served straight from its zip. [names] maps normalised entry names
 * ([EpubPaths]) to the zip's raw names — the only way to reach an entry; [spine] = the chapters (normalised names).
 */
class EpubBook internal constructor(
    val zip: ZipAccess,
    val title: String?,
    val spine: List<String>,
    private val names: Map<String, String>,
    private val sizes: Map<String, Long>,
    private val types: Map<String, String>,
    val limits: ZipLimits,
) : java.io.Closeable {
    fun has(path: String): Boolean = path in names

    /** The entry's media type from the manifest (null = not in the manifest). */
    fun mediaType(path: String): String? = types[path]

    /** Declared (central directory) size of [path], -1 = unknown entry. */
    fun declaredSize(path: String): Long = sizes[path] ?: -1

    /**
     * A counting stream of [path] (normalised), null = not in the book. B7 (CO215): its own budget, not one for the
     * whole time the book is open (paging back reads chapters again); [open] checked the declared total, and no entry
     * gives more than its declared size.
     */
    fun stream(path: String): InputStream? {
        val raw = names[path] ?: return null
        return limits.counting(zip.open(raw), sizes[path] ?: -1, limits.budget())
    }

    /** All bytes of [path] through the limits (throws [ZipLimitException] / [IOException]). */
    fun read(path: String): ByteArray? = stream(path)?.let { limits.readAll(it) }

    override fun close() = zip.close()

    companion object {
        /** Font obfuscation (IDPF, Adobe) is not DRM: such books open (design §5.5: "non-font entries"). */
        val FONT_ALGORITHMS = setOf("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC")

        fun isDrm(algorithms: List<String>): Boolean = algorithms.any { it.trim() !in FONT_ALGORITHMS }

        /** Opens [zip] (closed again on any result but [EpubResult.Ok]). */
        fun open(zip: ZipAccess, limits: ZipLimits, xml: EpubXml): EpubResult {
            val r = try {
                openInner(zip, limits, xml)
            } catch (e: ZipLimitException) {
                EpubResult.TooBig(e.message ?: "limit")
            } catch (e: IOException) {
                EpubResult.BadZip(e.javaClass.simpleName)
            } catch (e: RuntimeException) { // a zip implementation's IllegalStateException / IllegalArgumentException
                EpubResult.BadZip(e.javaClass.simpleName)
            }
            if (r !is EpubResult.Ok) runCatching { zip.close() }
            return r
        }

        private fun openInner(zip: ZipAccess, limits: ZipLimits, xml: EpubXml): EpubResult {
            val entries = zip.entries
            limits.check(entries)?.let { return EpubResult.TooBig(it) }
            val names = LinkedHashMap<String, String>()
            val sizes = HashMap<String, Long>()
            for (e in entries) {
                val n = EpubPaths.normalise(e.name) ?: continue // `..`, `/x`, `a\b`, folders: never reachable
                if (n !in names) {
                    names[n] = e.name
                    sizes[n] = e.size
                }
            }
            val budget = limits.budget()
            fun text(path: String): String? {
                val raw = names[path] ?: return null
                val bytes = limits.readAll(limits.counting(zip.open(raw), sizes[path] ?: -1, budget))
                return XmlText.stripDoctype(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"))
            }
            val container = text("META-INF/container.xml") ?: return EpubResult.ParseError("no_container")
            text("META-INF/encryption.xml")?.let { enc ->
                val algs = xml.encryptionAlgorithms(enc) ?: return EpubResult.ParseError("encryption_xml")
                if (isDrm(algs)) return EpubResult.Drm
            }
            val opfPath = xml.rootfile(container)?.let { EpubPaths.resolve("", it) } ?: return EpubResult.ParseError("no_rootfile")
            val opfText = text(opfPath) ?: return EpubResult.ParseError("no_opf")
            val opf = xml.opf(opfText) ?: return EpubResult.ParseError("opf")
            val base = EpubPaths.dirOf(opfPath)
            val types = HashMap<String, String>()
            val byId = HashMap<String, String>()
            for ((id, item) in opf.manifest) {
                val p = EpubPaths.resolve(base, item.href) ?: continue
                byId[id] = p
                types[p] = item.mediaType
            }
            val spine = opf.spine.mapNotNull { byId[it] }.filter { it in names }
            if (spine.isEmpty()) return EpubResult.ParseError("empty_spine")
            return EpubResult.Ok(EpubBook(zip, opf.title?.trim()?.takeIf { it.isNotEmpty() }, spine, names, sizes, types, limits))
        }
    }
}

/** XML text before parsing (design §5.5): a `<!DOCTYPE …>` (with its internal subset and `<!ENTITY>`s) is removed, never resolved. */
object XmlText {
    fun stripDoctype(s: String): String {
        val start = s.indexOf("<!DOCTYPE")
        if (start < 0) return s
        var i = start + 9
        var depth = 0
        var quote = 0.toChar()
        while (i < s.length) {
            val c = s[i]
            when {
                quote != 0.toChar() -> if (c == quote) quote = 0.toChar()
                c == '"' || c == '\'' -> quote = c
                c == '[' -> depth++
                c == ']' -> depth--
                c == '>' && depth <= 0 -> return s.substring(0, start) + stripDoctype(s.substring(i + 1))
            }
            i++
        }
        return s.substring(0, start) // unterminated: drop the rest
    }
}
