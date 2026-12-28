package app.ferry.core.reader

/**
 * 2.3 Ph59 (D3, design §9): Markdown as plain HTML for the reader. **Everything is escaped first** ([TextParts.escape]); the only
 * tags in the result are the fixed ones written here, none with anything of the file inside it. Headings, bold, italic, code,
 * lists, quotes and lines; all else (links, pictures, HTML, tables) stays as it is written, so nothing can be fetched or
 * tapped. Every step looks at a character a fixed number of times: a hostile file can't make it slow (`MarkdownTest`).
 */
object Markdown {
    /** Above it a file is shown as plain text (design §9). */
    const val MAX_BYTES = 5L * 1024 * 1024

    /** Lists and quotes inside each other: deeper ones are shown as text. */
    private const val DEEPEST = 10

    fun isMarkdown(name: String): Boolean = name.length > 3 && name.endsWith(".md", ignoreCase = true)

    /** A block of code that has begun: its mark (` or ~) and how many of them. */
    data class Fence(val mark: Char, val length: Int)

    /** The block of code that is still open after [text], when [open] was before it: a large file is converted in parts. */
    fun fenceAfter(text: String, open: Fence?): Fence? {
        var now = open
        for (l in lines(text)) now = if (now == null) fence(l) else if (closes(l, now)) null else now
        return now
    }

    /** [text] (as it is in the file) as HTML; [open]: it begins inside a block of code. */
    fun html(text: String, open: Fence? = null): String {
        val all = lines(TextParts.escape(text))
        val out = StringBuilder(text.length + text.length / 4)
        val from = if (open == null) 0 else code(all, 0, open, 0, out)
        blocks(all.subList(from, all.size), 0, out)
        return out.toString()
    }

    private fun lines(text: String): List<String> = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')

    // ---- what kind of line it is; the quote mark is already `&gt;` here

    private fun indent(l: String): Int = l.indexOfFirst { it != ' ' }.let { if (it < 0) l.length else it }

    /** Tabs at the start count as four spaces. */
    private fun untab(l: String): String {
        val end = l.indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) l.length else it }
        return if (l.indexOf('\t').let { it < 0 || it >= end }) l else l.substring(0, end).replace("\t", "    ") + l.substring(end)
    }

    private fun fence(l: String): Fence? {
        val s = l.trimStart()
        val c = s.firstOrNull() ?: return null
        if (c != '`' && c != '~') return null
        val n = s.indexOfFirst { it != c }.let { if (it < 0) s.length else it }
        return if (n >= 3 && (c == '~' || s.indexOf('`', n) < 0)) Fence(c, n) else null
    }

    private fun closes(l: String, f: Fence): Boolean = l.trim().let { s -> s.length >= f.length && s.all { it == f.mark } }

    /** "## Title ##" → 2 and "Title". */
    private fun heading(l: String): Pair<Int, String>? {
        val s = l.trim()
        val n = s.indexOfFirst { it != '#' }.let { if (it < 0) s.length else it }
        if (n !in 1..6 || (n < s.length && s[n] != ' ')) return null
        val title = s.substring(n).trim()
        val cut = title.trimEnd('#')
        return n to if (cut.isEmpty() || cut.endsWith(' ')) cut.trim() else title
    }

    private fun rule(l: String): Boolean {
        val c = l.firstOrNull { it != ' ' } ?: return false
        return (c == '-' || c == '*' || c == '_') && l.all { it == c || it == ' ' } && l.count { it == c } >= 3
    }

    private const val QUOTE = "&gt;"
    private fun quote(l: String): Boolean = l.trimStart().startsWith(QUOTE)
    private fun unquote(l: String): String = l.trimStart().removePrefix(QUOTE).removePrefix(" ")

    /** A list item: its mark (`-`, `*`, `+`, `.` or `)`), its number, and where its text starts. */
    private class Item(val mark: Char, val number: String?, val text: Int)

    private fun item(l: String): Item? {
        val i = indent(l)
        if (i > 3 || i >= l.length) return null
        var e = i
        while (e < l.length && e - i < 9 && l[e] in '0'..'9') e++
        val number = l.substring(i, e).ifEmpty { null }
        val mark = l.getOrNull(e) ?: return null
        if (if (number == null) mark != '-' && mark != '*' && mark != '+' else mark != '.' && mark != ')') return null
        e++
        if (e == l.length) return Item(mark, number, e)
        if (l[e] != ' ') return null
        val spaces = indent(l.substring(e, minOf(l.length, e + 5)))
        return Item(mark, number, e + if (spaces > 4) 1 else spaces)
    }

    private fun table(l: String) = l.trimStart().startsWith("|")

    /** A line that ends the paragraph before it. */
    private fun begins(l: String): Boolean = indent(l) < 4 && (fence(l) != null || heading(l) != null || rule(l) || quote(l) || item(l) != null || table(l))

    // ---- blocks

    /** The code from line [from] to the end of the block (or of the text), without the first [indent] spaces; returns the line after it. */
    private fun code(all: List<String>, from: Int, f: Fence, indent: Int, out: StringBuilder): Int {
        var i = from
        out.append("<pre><code>")
        while (i < all.size && !closes(all[i], f)) {
            out.append(all[i].drop(minOf(indent, indent(all[i])))).append('\n')
            i++
        }
        out.append("</code></pre>\n")
        return minOf(i + 1, all.size)
    }

    private fun blocks(raw: List<String>, depth: Int, out: StringBuilder) {
        if (depth > DEEPEST) {
            out.append("<p>").append(raw.joinToString("\n")).append("</p>\n")
            return
        }
        var i = 0
        while (i < raw.size) {
            val l = untab(raw[i])
            val f = fence(l)
            val h = heading(l)
            when {
                l.isBlank() -> i++
                indent(l) >= 4 -> {
                    out.append("<pre><code>")
                    while (i < raw.size && untab(raw[i]).let { it.isBlank() || indent(it) >= 4 }) out.append(untab(raw[i++]).drop(4)).append('\n')
                    out.append("</code></pre>\n")
                }
                f != null -> i = code(raw, i + 1, f, indent(l), out)
                h != null -> {
                    out.append("<h${h.first}>").append(inline(h.second)).append("</h${h.first}>\n")
                    i++
                }
                rule(l) -> {
                    out.append("<hr>\n")
                    i++
                }
                quote(l) -> {
                    val inner = ArrayList<String>()
                    while (i < raw.size && (quote(raw[i]) || (inner.last().isNotBlank() && raw[i].isNotBlank() && !begins(untab(raw[i]))))) {
                        inner += if (quote(raw[i])) unquote(raw[i]) else raw[i]
                        i++
                    }
                    out.append("<blockquote>\n")
                    blocks(inner, depth + 1, out)
                    out.append("</blockquote>\n")
                }
                item(l) != null -> i = list(raw, i, depth, out)
                table(l) -> { // as it is written, in letters of one width, so its columns stay under each other
                    out.append("<pre>")
                    while (i < raw.size && table(raw[i])) out.append(raw[i++].trim()).append('\n')
                    out.append("</pre>\n")
                }
                else -> i = paragraph(raw, i, out)
            }
        }
    }

    private fun paragraph(raw: List<String>, from: Int, out: StringBuilder): Int {
        val text = StringBuilder(raw[from].trimStart())
        var i = from + 1
        while (i < raw.size) {
            val l = untab(raw[i])
            if (l.isBlank()) break
            val s = l.trim()
            if (indent(l) < 4 && (s.all { it == '=' } || (s.length > 1 && s.all { it == '-' }))) { // the line under a title
                val n = if (s[0] == '=') 1 else 2
                out.append("<h$n>").append(inline(text.toString().trim())).append("</h$n>\n")
                return i + 1
            }
            if (begins(l)) break
            text.append('\n').append(l.trimStart())
            i++
        }
        out.append("<p>").append(inline(text.toString().trimEnd())).append("</p>\n")
        return i
    }

    private fun list(raw: List<String>, from: Int, depth: Int, out: StringBuilder): Int {
        var i = from
        val first = item(untab(raw[from]))!!
        val tag = if (first.number == null) "ul" else "ol"
        out.append("<$tag").append(first.number?.toInt()?.takeIf { it != 1 }?.let { " start=\"$it\"" }.orEmpty()).append(">\n")
        while (i < raw.size) {
            val l = untab(raw[i])
            val m = item(l)?.takeIf { it.mark == first.mark && !rule(l) } ?: break
            val body = arrayListOf(l.substring(m.text))
            i++
            while (i < raw.size) {
                val n = untab(raw[i])
                body += when {
                    n.isBlank() -> ""
                    indent(n) >= m.text -> n.substring(m.text)
                    body.last().isBlank() || begins(n) -> break
                    else -> n.trimStart()
                }
                i++
            }
            out.append("<li>")
            blocks(body, depth + 1, out)
            out.append("</li>\n")
        }
        out.append("</$tag>\n")
        return i
    }

    // ---- inside a line

    private const val ESCAPABLE = "\\`*_{}[]()#+-.!|~&"

    private class Open(val mark: Char, val length: Int, val at: Int)

    private fun word(c: Char?) = c != null && c.isLetterOrDigit()

    /** Bold, italic, code and line ends in [s], which is already escaped. Marks that don't match stay as they are. */
    private fun inline(s: String): String {
        val out = ArrayList<String>()
        val text = StringBuilder()
        val open = ArrayList<Open>()
        val waiting = HashMap<Pair<Char, Int>, Int>() // how many of each are in `open`
        val noEnd = HashSet<Int>() // runs of ` that have no partner any more
        fun flush() { out += text.toString(); text.setLength(0) }
        fun runAt(i: Int): Int { var e = i; while (e < s.length && s[e] == s[i]) e++; return e - i }
        fun drop() = open.removeAt(open.size - 1).also { waiting[it.mark to it.length] = waiting.getValue(it.mark to it.length) - 1 }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when (c) {
                '\\' -> {
                    val next = s.getOrNull(i + 1)
                    when {
                        next == '\n' -> text.append("<br>")
                        next != null && next in ESCAPABLE -> text.append(next)
                        else -> { text.append(c); i-- }
                    }
                    i += 2
                }
                '\n' -> {
                    if (text.endsWith("  ")) {
                        text.setLength(text.trimEnd(' ').length)
                        text.append("<br>")
                    }
                    text.append(c)
                    i++
                }
                '`' -> {
                    val n = runAt(i)
                    var e = i + n
                    while (n !in noEnd && e < s.length) { if (s[e] != '`') e++ else { val m = runAt(e); if (m == n) break; e += m } }
                    if (n in noEnd || e >= s.length) {
                        noEnd += n
                        text.append(s, i, i + n)
                        i += n
                    } else {
                        text.append("<code>").append(s.substring(i + n, e).trim()).append("</code>")
                        i = e + n
                    }
                }
                '*', '_' -> {
                    val n = runAt(i)
                    val before = s.getOrNull(i - 1)
                    val after = s.getOrNull(i + n)
                    val opens = after != null && !after.isWhitespace() && (c == '*' || !word(before))
                    val closes = before != null && !before.isWhitespace() && (c == '*' || !word(after))
                    var left = n
                    while (left > 0) {
                        val fits = { o: Open -> o.mark == c && o.length <= left }
                        if (n <= 3 && closes && (1..minOf(2, left)).any { (waiting[c to it] ?: 0) > 0 }) {
                            while (!fits(open.last())) drop() // begun inside, never ended: stays as written
                            val o = drop()
                            val tag = if (o.length == 2) "strong" else "em"
                            out[o.at] = "<$tag>"
                            text.append("</$tag>")
                            left -= o.length
                        } else if (n <= 3 && opens) {
                            val len = minOf(2, left)
                            flush()
                            open += Open(c, len, out.size)
                            waiting[c to len] = (waiting[c to len] ?: 0) + 1
                            out += c.toString().repeat(len)
                            left -= len
                        } else {
                            text.append(s, i, i + left)
                            left = 0
                        }
                    }
                    i += n
                }
                else -> { text.append(c); i++ }
            }
        }
        flush()
        return out.joinToString("")
    }
}
