package app.ferry.core.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.charset.Charset
import java.util.Random

/** 2.3 Ph55 (D§8.2): text files in parts; put together they are the whole text, whatever the encoding. */
class TextPartsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun parts(b: ByteArray): TextParts = TextParts.open(tmp.newFile().apply { writeBytes(b) })
    private fun TextParts.all() = (0 until count).joinToString("") { text(it) }

    private val lines = (1..6000).joinToString("") { "Line $it — déjà vu, 東京, \uD83D\uDE00 and some more words.\n" }

    @Test fun everyEncodingGivesTheWholeText() {
        val cases = listOf(
            lines.toByteArray(Charsets.UTF_8) to "UTF-8",
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + lines.toByteArray(Charsets.UTF_8) to "UTF-8",
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + lines.toByteArray(Charsets.UTF_16LE) to "UTF-16LE",
            byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + lines.toByteArray(Charsets.UTF_16BE) to "UTF-16BE",
        )
        for ((b, name) in cases) parts(b).use { p ->
            assertEquals(name, p.charset.name())
            assertEquals(name, lines, p.all())
            assertTrue("$name ${p.count}", p.count > 3)
            for (i in 0 until p.count - 1) assertTrue("$name part $i ends at a line end", p.text(i).endsWith("\n"))
        }
        val west = (1..3000).joinToString("") { "Grüße für 5 € – „café“ $it\r\n" }
        parts(west.toByteArray(Charset.forName("windows-1252"))).use {
            assertEquals("windows-1252", it.charset.name().lowercase())
            assertEquals(west, it.all())
            for (i in 0 until it.count - 1) assertTrue(it.text(i).endsWith("\r\n"))
        }
    }

    @Test fun partsAreAbout32KbAndNeverOver64() {
        parts(lines.toByteArray()).use { p ->
            for (i in 0 until p.count - 1) assertTrue(p.text(i).toByteArray().size in TextParts.PART..TextParts.PART + 200)
        }
        val r = Random(3)
        repeat(40) { round -> // lines of any length, with and without spaces
            val s = buildString {
                repeat(8) {
                    val n = r.nextInt(120_000)
                    val every = if (r.nextBoolean()) r.nextInt(90_000) + 1 else 0
                    for (k in 1..n) append(if (every > 0 && k % every == 0) ' ' else "aé東"[r.nextInt(3)])
                    append(listOf("\n", "\r\n", "\r", "")[r.nextInt(4)])
                }
            }
            for (cs in listOf(Charsets.UTF_8, Charsets.UTF_16LE)) {
                val mark = if (cs == Charsets.UTF_16LE) byteArrayOf(0xFF.toByte(), 0xFE.toByte()) else ByteArray(0)
                parts(mark + s.toByteArray(cs)).use { p ->
                    assertEquals("round $round $cs", s, p.all())
                    for (i in 0 until p.count) {
                        val t = p.text(i)
                        assertTrue("round $round $cs part $i", t.toByteArray(cs).size in 1..TextParts.MAX)
                        assertFalse("half a character", t.contains('\uFFFD'))
                    }
                }
            }
        }
    }

    @Test fun oneLineOf5MbIsCutAtSpacesOrBetweenCharacters() {
        val spaced = "word and ".repeat(5 * 1024 * 1024 / 9)
        parts(spaced.toByteArray()).use { p ->
            assertEquals(spaced, p.all())
            for (i in 0 until p.count - 1) assertTrue(p.text(i).endsWith(" "))
        }
        val solid = "a" + "\uD83D\uDE00".repeat(100_000) // never cut in the middle of an emoji (re-check R3)
        for (cs in listOf(Charsets.UTF_8, Charsets.UTF_16BE)) {
            val mark = if (cs == Charsets.UTF_16BE) byteArrayOf(0xFE.toByte(), 0xFF.toByte()) else ByteArray(0)
            parts(mark + solid.toByteArray(cs)).use { p ->
                assertEquals(solid, p.all())
                for (i in 0 until p.count) {
                    assertFalse(Character.isLowSurrogate(p.text(i).first()))
                    assertFalse(p.text(i).contains('\uFFFD'))
                }
            }
        }
    }

    @Test fun smallAndEmptyFiles() {
        parts(ByteArray(0)).use { assertEquals(1, it.count); assertEquals("", it.text(0)) }
        parts("x".toByteArray()).use { assertEquals("x", it.text(0)) }
        parts(byteArrayOf(0xFF.toByte(), 0xFE.toByte())).use { assertEquals(listOf(1, ""), listOf(it.count, it.text(0))) }
        parts("a".repeat(60_000).toByteArray()).use { assertEquals(1, it.count) }
    }

    @Test fun utf8CutOffAtTheEndIsStillUtf8AndBrokenIsNot() {
        val b = "déjà 東".toByteArray()
        parts(b.copyOf(b.size - 1)).use { assertEquals("UTF-8", it.charset.name()); assertTrue(it.text(0).startsWith("déjà ")) }
        for (bad in listOf(byteArrayOf(0xC0.toByte(), 0x80.toByte()), byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()), byteArrayOf(0x41, 0xE9.toByte(), 0x41))) {
            parts(bad).use { assertEquals("windows-1252", it.charset.name().lowercase()) }
        }
    }

    @Test fun nothingInATextIsMarkup() {
        assertEquals("&lt;script&gt;alert(&quot;1&quot;) &amp;amp;&lt;/script&gt;", TextParts.escape("<script>alert(\"1\") &amp;</script>"))
    }

    @Test fun controlCharactersAreReplaced() {
        assertEquals("o\uFFFD\uFFFDk", TextParts.escape("o\u0000\u0007k"))
        assertEquals("tab\there\r\n", TextParts.escape("tab\there\r\n"))
    }
}
