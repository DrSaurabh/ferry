package app.ferry

import app.ferry.ui.tv.doc.TextDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A7 (CS3): a text file with one huge line or binary bytes never becomes one giant TV paragraph. */
class TextDocTest {
    @Test fun longLinesAreCutIntoPieces() {
        val t = TextDoc.decode(("a".repeat(5_000) + "\nshort").toByteArray())
        assertEquals(listOf(2_000, 2_000, 1_000, 5), t.lines.map { it.length })
        assertEquals("short", t.lines.last())
    }

    @Test fun controlCharactersAreReplaced() {
        val t = TextDoc.decode(byteArrayOf('o'.code.toByte(), 0, 7, 'k'.code.toByte()))
        assertEquals("o��k", t.lines.single())
        assertTrue(TextDoc.decode("tab\there".toByteArray()).lines.single() == "tab    here")
    }

    @Test fun anEmojiIsNeverCutInHalf() { // re-check R3
        val line = "a".repeat(1_999) + "\uD83D\uDE00" + "b"
        val t = TextDoc.decode(line.toByteArray())
        assertEquals(listOf(1_999, 3), t.lines.map { it.length })
        assertEquals("\uD83D\uDE00b", t.lines[1])
    }
}
