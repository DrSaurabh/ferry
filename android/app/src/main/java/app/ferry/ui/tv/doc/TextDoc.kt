package app.ferry.ui.tv.doc

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Ph17b (design §4, T8): a text file for the TV — the first [MAX_BYTES] only, UTF-8, or ISO-8859-1 when the bytes
 * are not UTF-8 (a cut in the middle of a UTF-8 character at the 1 MB edge is dropped, not a reason to fall back).
 */
object TextDoc {
    const val MAX_BYTES = 1024 * 1024

    class Text(val lines: List<String>, val truncated: Boolean, val charset: String)

    fun read(f: File): Text {
        val bytes = f.inputStream().use { it.readNBytesCompat(MAX_BYTES + 1) }
        val truncated = bytes.size > MAX_BYTES
        return decode(if (truncated) bytes.copyOf(MAX_BYTES) else bytes, truncated)
    }

    fun decode(bytes: ByteArray, truncated: Boolean = false): Text {
        val dec = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try {
            dec.decode(ByteBuffer.wrap(bytes, 0, utf8Cut(bytes, truncated))).toString() to "UTF-8"
        } catch (e: CharacterCodingException) {
            String(bytes, StandardCharsets.ISO_8859_1) to "ISO-8859-1"
        }
        val body = text.first.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ")
        return Text(body.split('\n').flatMap { piece(clean(it)) }, truncated, text.second)
    }

    /** A7 (CS3): a very long line (minified data, a file without line breaks) is shown in pieces, so the TV never lays
     *  out one huge paragraph. */
    const val MAX_LINE = 2_000

    private fun piece(line: String): List<String> {
        if (line.length <= MAX_LINE) return listOf(line)
        val out = ArrayList<String>()
        var i = 0
        while (i < line.length) {
            var end = minOf(i + MAX_LINE, line.length)
            // R3: never cut between the two halves of an emoji (surrogate pair).
            if (end < line.length && Character.isLowSurrogate(line[end]) && end - 1 > i) end--
            out += line.substring(i, end)
            i = end
        }
        return out
    }

    /** A7 (CS3): control characters (binary data read as text) become U+FFFD instead of invisible boxes. */
    private fun clean(line: String): String =
        if (line.none { it < ' ' }) line else buildString(line.length) { for (c in line) append(if (c < ' ') '\uFFFD' else c) }

    /** Where the last complete UTF-8 character ends when the bytes were cut at the size limit. */
    private fun utf8Cut(b: ByteArray, truncated: Boolean): Int {
        if (!truncated || b.isEmpty()) return b.size
        var i = b.size - 1
        var back = 0
        while (i >= 0 && back < 4 && (b[i].toInt() and 0xC0) == 0x80) { i--; back++ }
        if (i < 0) return b.size
        val lead = b[i].toInt() and 0xFF
        val need = when {
            lead < 0x80 -> 1
            lead >= 0xF0 -> 4
            lead >= 0xE0 -> 3
            lead >= 0xC0 -> 2
            else -> 1
        }
        return if (back + 1 < need) i else b.size
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < n) {
            val r = read(buf, 0, minOf(buf.size, n - out.size()))
            if (r < 0) break
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }
}
