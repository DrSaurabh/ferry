package app.ferry.core.reader

import app.ferry.core.Limits23
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset

/**
 * 2.3 Ph55 (D§8.2): a text file as parts of about [PART] bytes, so the reader never lays out a whole large file. Parts
 * end at a line end; without one within [MAX] bytes at a space, else between two characters. Only one part is in
 * memory at a time. Encoding: the file's mark (UTF-8, UTF-16), else valid UTF-8, else Windows-1252. The parts put
 * together are exactly the file's text (`TextPartsTest`).
 */
class TextParts private constructor(private val file: RandomAccessFile, val charset: Charset, private val starts: LongArray, private val end: Long) : Closeable {
    val count: Int get() = starts.size

    /** The text of part [i], as it is in the file (without the mark at its start). */
    @Synchronized
    fun text(i: Int): String {
        val from = starts[i]
        val to = if (i + 1 < starts.size) starts[i + 1] else end
        val b = ByteArray((to - from).toInt())
        file.seek(from)
        file.readFully(b)
        return String(b, charset)
    }

    @Synchronized
    override fun close() = file.close()

    companion object {
        const val PART = Limits23.TEXT_PART_BYTES
        const val MAX = 2 * PART
        private const val WINDOW = MAX + 4 // room to see the character after a cut

        fun open(f: File): TextParts {
            val r = RandomAccessFile(f, "r")
            try {
                val size = r.length()
                val head = ByteArray(minOf(3L, size).toInt()).also { r.readFully(it) }.map { it.toInt() and 0xFF }
                val (cs, skip) = when {
                    head.size >= 3 && head[0] == 0xEF && head[1] == 0xBB && head[2] == 0xBF -> Charsets.UTF_8 to 3
                    head.size >= 2 && head[0] == 0xFF && head[1] == 0xFE -> Charsets.UTF_16LE to 2
                    head.size >= 2 && head[0] == 0xFE && head[1] == 0xFF -> Charsets.UTF_16BE to 2
                    f.inputStream().use { Utf8Check().all(it) } -> Charsets.UTF_8 to 0
                    else -> Charset.forName("windows-1252") to 0
                }
                val starts = ArrayList<Long>()
                val buf = ByteArray(WINDOW)
                var at = skip.toLong()
                do {
                    starts += at
                    r.seek(at)
                    val n = minOf(WINDOW.toLong(), size - at).toInt()
                    r.readFully(buf, 0, n)
                    at += if (n <= PART) n else cut(buf, n, cs)
                } while (at < size)
                return TextParts(r, cs, starts.toLongArray(), size)
            } catch (e: Throwable) {
                r.close()
                throw e
            }
        }

        /** How many of the [n] bytes in [b] make the next part (more than 0). */
        private fun cut(b: ByteArray, n: Int, cs: Charset): Int {
            val unit = if (cs == Charsets.UTF_16LE || cs == Charsets.UTF_16BE) 2 else 1
            val lo = if (cs == Charsets.UTF_16LE) 0 else unit - 1 // the byte that holds the letter of a simple character
            fun at(i: Int): Int = when { // the character at byte i when it is a simple one, else -1
                i + unit > n -> -1
                unit == 1 -> b[i].toInt() and 0xFF
                b[i + 1 - lo].toInt() != 0 -> -1
                else -> b[i + lo].toInt() and 0xFF
            }
            fun line(i: Int) = at(i) == 0x0A || (at(i) == 0x0D && i + unit < n && at(i + unit) != 0x0A)
            fun space(i: Int) = at(i) == 0x20 || at(i) == 0x09
            val limit = minOf(n, MAX) - unit
            if (n < WINDOW && n <= MAX && (PART..limit step unit).none { line(it) }) return n // the rest of the file is short
            for (hit in listOf<(Int) -> Boolean>(::line, ::space)) {
                (PART..limit step unit).firstOrNull(hit)?.let { return it + unit }
                (PART - unit downTo 0 step unit).firstOrNull(hit)?.let { return it + unit }
            }
            var i = PART
            if (unit == 1 && cs == Charsets.UTF_8) while (i > PART - 4 && (b[i].toInt() and 0xC0) == 0x80) i--
            if (unit == 2 && (b[i + 1 - lo].toInt() and 0xFC) == 0xDC) i -= 2 // not between the two halves of an emoji
            return i
        }

        private val ESCAPE = Regex("[&<>\"\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]")

        /** [text] for the page: nothing in it can be markup; control characters (binary data) are shown as U+FFFD. */
        fun escape(text: String): String = ESCAPE.replace(text) {
            when (it.value) {
                "&" -> "&amp;"
                "<" -> "&lt;"
                ">" -> "&gt;"
                "\"" -> "&quot;"
                else -> "\uFFFD"
            }
        }
    }
}

/** Is it valid UTF-8 (no overlong forms, no surrogates)? A character cut off by the end of the file is forgiven. */
internal class Utf8Check {
    private var need = 0
    private var min = 0x80
    private var max = 0xBF

    fun all(i: java.io.InputStream): Boolean {
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = i.read(buf)
            if (n < 0) return true
            for (k in 0 until n) if (!next(buf[k].toInt() and 0xFF)) return false
        }
    }

    private fun next(c: Int): Boolean {
        if (need > 0) {
            if (c < min || c > max) return false
            need--
            min = 0x80
            max = 0xBF
            return true
        }
        when (c) {
            in 0x00..0x7F -> {}
            in 0xC2..0xDF -> need = 1
            0xE0 -> { need = 2; min = 0xA0 }
            0xED -> { need = 2; max = 0x9F }
            in 0xE1..0xEF -> need = 2
            0xF0 -> { need = 3; min = 0x90 }
            0xF4 -> { need = 3; max = 0x8F }
            in 0xF1..0xF3 -> need = 3
            else -> return false
        }
        return true
    }
}
