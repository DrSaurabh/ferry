package app.ferry

import androidx.media3.common.PlaybackException
import app.ferry.core.device.DeviceKey
import app.ferry.core.fs.FsLoc
import app.ferry.service.Downloads
import app.ferry.share.DownloadsMediaSource
import app.ferry.ui.phone.send.PreviewWords
import app.ferry.ui.reader.ReaderPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Small rules repaired after the 2.3 code audit (`docs/v2.3-07-code-audit.md`). */
class AuditRulesTest {
    private fun page(html: String) = String(ReaderPages.inject(html.toByteArray(), plain = false))

    /** CO302: XHTML shown as HTML. */
    @Test fun tagsThatCloseThemselvesGetAnEnd() {
        val p = page("<html><head><title/><script src=\"a.js\"/><link href=\"a.css\"/></head><body><p>one<br/><a id=\"page_12\"/>two <img src='x.png'/></p><DIV class=\"b\" />" +
            "<a href=\"b.xhtml\">link</a><svg><path d=\"M0\"/></svg><p>1 / 2 /> 3</p></body></html>")
        for (s in listOf("<title></title>", "<script src=\"a.js\"></script>", "<link href=\"a.css\"/>", "one<br/><a id=\"page_12\"></a>two <img src='x.png'/>", "<DIV class=\"b\" ></DIV>",
            "<a href=\"b.xhtml\">link</a>", "<path d=\"M0\"></path>", "<p>1 / 2 /> 3</p>")) assertTrue("$s in $p", s in p)
        assertTrue("only links have the links' colour", ReaderPages.css(plain = false, rtl = false).let { "a[href] { color" in it && "\na { color" !in it })
    }

    /** CS301: the same number of two PCs is two rows; never an explorer row, never "all" (negative). */
    @Test fun aRowBelongsToItsPc() {
        val (a, b) = DeviceKey("aaaaaaaaaaaaaaaa", "PC A") to DeviceKey("bbbbbbbbbbbbbbbb", "PC B")
        for (id in 1..200) {
            assertNotEquals(Downloads.outId(a, id), Downloads.outId(b, id))
            assertTrue(Downloads.outId(a, id) in 0 until 0x40000000)
        }
        assertEquals(200, (1..200).map { Downloads.outId(a, it) }.toSet().size)
        assertTrue(Downloads.fsId(a, FsLoc("T", listOf("x"))) >= 0x40000000)
    }

    /** CS303: SQLite counts letters, Kotlin counts an emoji twice. */
    @Test fun anEmojiIsOneLetter() = assertEquals("Download/Trip ".length + 2, DownloadsMediaSource.letters("Download/Trip \uD83C\uDFD6/"))

    /** CO315. */
    @Test fun aBlackPreviewSaysWhy() {
        assertEquals(R.string.preview_cant_show, PreviewWords.of(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertEquals(R.string.preview_cant_show, PreviewWords.of(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertEquals(R.string.preview_no_answer, PreviewWords.of(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(R.string.look_cant_open, PreviewWords.of(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
    }

    /** CO310: what stands under a file of a phone or TV never speaks of the PC. */
    @Test fun savingFromAPhoneNamesThePhone() {
        for (name in listOf("save_failed_away", "save_failed_gone", "save_failed_changed")) {
            val s = Regex("<string name=\"$name\">([^<]*)").find(RepoFiles.strings)!!.groupValues[1]
            assertTrue(s, "%1\$s" in s)
            assertFalse(s, Regex("\\bPC\\b").containsMatchIn(s))
        }
    }

    /** CO306: no player and no client of its own beside the one that stays at home. */
    @Test fun everyPlayerReadsThroughFerrysClient() {
        val bad = RepoFiles.kotlinFiles("android/app/src/main/java").flatMap { f -> f.readLines().filter { l ->
            Regex("""DefaultDataSource\.Factory\(ctx\)|DefaultHttpDataSource|ExoPlayer\.Builder\(ctx\)\.(?!setMediaSourceFactory)""").containsMatchIn(l) }.map { "${f.name}: ${it.trim()}" } }
        assertEquals(emptyList<String>(), bad)
    }
}
