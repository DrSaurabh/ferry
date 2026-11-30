package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.doc.TvDocState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph17b, T8): PC-D's `notes-long.txt` (400 UTF-8 lines with accents and kanji) → shown from line 1 at
 * 28 sp; Down scrolls by a screen; the Menu has Something's wrong and About; Back → Home.
 */
@RunWith(AndroidJUnit4::class)
class TxtViewerTest {
    @Test
    fun longTextScrollsByAScreen() {
        val t = DocHelpers.launchOnPcD("notes-long.txt") ?: return
        try {
            DocHelpers.open(t, "notes-long.txt")
            SendHelpers.waitUntil("text read (lines=${TvDocState.lines})", 20_000) { TvDocState.lines >= 400 }
            SendHelpers.waitText("Line 1 — Ferry notes on the TV: déjà vu, naïve café, 東京.")
            assertEquals(0, TvDocState.firstLine)
            SendHelpers.settle()
            Shots.take("tv-txt-top")
            t.key(KeyEvent.KEYCODE_DPAD_DOWN)
            SendHelpers.waitUntil("scrolled by a screen (first line ${TvDocState.firstLine})", 5_000) { TvDocState.firstLine >= 5 }
            Probe.record("txt_scroll", "first visible line after one Down: ${TvDocState.firstLine}")
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            assertEquals(listOf("wrong", "about"), TvMenu.openItems)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("menu closed", 5_000) { TvMenu.open.value == null }
            assertTrue(t.screen() is Screen.TvDoc)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
        } finally {
            DocHelpers.close()
        }
    }
}
