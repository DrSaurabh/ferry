package app.ferry.core.epub

/**
 * Ph30 (T21, design §5.5): EPUB entry names. A book is served straight from its zip (never extracted), and only
 * through a map built from the zip's own entry list, keyed by [normalise]d names: no `..`, no leading `/`, no `\`,
 * no empty or `.` parts, no drive letters. Hrefs inside the book are [resolve]d against their document's folder and
 * must land on a normalised name too. Pure Kotlin (`EpubPathsTest`).
 */
object EpubPaths {
    /** The entry name as the book map keys it, or null = never served. */
    fun normalise(name: String): String? {
        if (name.isEmpty() || name.length > 1024) return null
        if (name.startsWith("/") || name.contains('\\') || name.contains('\u0000')) return null
        if (name.length >= 2 && name[1] == ':') return null // "C:..."
        val parts = name.split('/')
        val out = ArrayList<String>(parts.size)
        for (p in parts) {
            when {
                p == ".." || p == "." || p.isEmpty() -> return null
                else -> out += p
            }
        }
        return out.joinToString("/")
    }

    /** The folder part of a normalised name ("" at the top), always ending in "/" when not empty. */
    fun dirOf(path: String): String = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

    /**
     * [href] (from a manifest, a link or an `<img>`; percent-encoded, may carry `#fragment` or `?query`) relative
     * to the folder [baseDir] (from [dirOf]) → a normalised entry name, or null (absolute URL, escapes the book,
     * bad encoding). `..` inside the book is allowed as long as the result stays inside.
     */
    fun resolve(baseDir: String, href: String): String? {
        val h = href.substringBefore('#').substringBefore('?')
        if (h.isEmpty()) return null
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(h)) return null // http:, data:, file:, javascript:
        val decoded = percentDecode(h) ?: return null
        if (decoded.startsWith("/") || decoded.contains('\\')) return null
        val stack = ArrayList<String>()
        for (p in (baseDir + decoded).split('/')) {
            when (p) {
                "", "." -> {}
                ".." -> if (stack.isEmpty()) return null else stack.removeAt(stack.size - 1)
                else -> stack += p
            }
        }
        if (stack.isEmpty()) return null
        return normalise(stack.joinToString("/"))
    }

    /** `%20` → space (UTF-8); null on a broken escape. */
    fun percentDecode(s: String): String? {
        if (!s.contains('%')) return s
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                if (i + 2 >= s.length) return null
                val hex = s.substring(i + 1, i + 3)
                val v = hex.toIntOrNull(16) ?: return null
                out.write(v)
                i += 3
            } else {
                out.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        return out.toString("UTF-8")
    }
}
