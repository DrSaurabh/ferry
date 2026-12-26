package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.reader.tv.TvBookState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph17b, T8; 2.3 Ph55): PC-D's `notes-long.txt` (400 UTF-8 lines with accents and kanji) → shown from line 1
 * in pages; Down turns the page, Up goes back; the Menu has Text size, Feedback and About; Back → Home; opened again it
 * is on the page it was left on.
 */
@RunWith(AndroidJUnit4::class)
class TxtViewerTest {
    @Test
    fun longTextTurnsPages() {
        val t = DocHelpers.launchOnPcD("notes-long.txt") ?: return
        try {
            DocHelpers.open(t, "notes-long.txt")
            SendHelpers.waitUntil("text shown (pages=${TvBookState.pages})", 20_000) { TvBookState.ready && TvBookState.pages > 10 }
            SendHelpers.waitUntil("footer ${TvBookState.footer}", 5_000) { TvBookState.footer == "Page 1 of ${TvBookState.pages} · 0 %" }
            assertTrue(t.main { TvBookState.reader!!.source.respond(app.ferry.ui.reader.ReaderPages.ORIGIN + "text/0.html").data.readBytes().toString(Charsets.UTF_8) }.contains(">Line 1 — Ferry notes on the TV: déjà vu, naïve café, 東京."))
            SendHelpers.settle()
            Shots.take("tv-txt-top")
            t.key(KeyEvent.KEYCODE_DPAD_DOWN)
            SendHelpers.waitUntil("page 2 (is ${TvBookState.page + 1})", 5_000) { TvBookState.page == 1 }
            t.key(KeyEvent.KEYCODE_DPAD_UP)
            SendHelpers.waitUntil("page 1 (is ${TvBookState.page + 1})", 5_000) { TvBookState.page == 0 }
            t.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            SendHelpers.waitUntil("page 2 again", 5_000) { TvBookState.page == 1 }
            Probe.record("txt_pages", "${TvBookState.pages} pages")
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            assertEquals(listOf("text_size", "wrong", "about"), TvMenu.openItems)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("menu closed", 5_000) { TvMenu.open.value == null }
            assertTrue(t.screen() is Screen.TvDoc)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
            DocHelpers.open(t, "notes-long.txt")
            SendHelpers.waitUntil("opened again", 20_000) { TvBookState.ready }
            assertEquals("on the page it was left on", 1, TvBookState.page)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home again", 10_000) { t.screen() is Screen.TvHome }
        } finally {
            DocHelpers.close()
        }
    }
}
