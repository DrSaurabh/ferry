package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvPlayerState
import app.ferry.ui.tv.TvViewerState
import app.ferry.ui.tv.TvZoomEvidence
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph17a, U1 TV levels [PO9]): Back goes one level up — Menu open → Back closes it; zoom mode → Back leaves
 * zoom mode; viewer / player → Back to Home; the Menu on Home → Back closes it and Ferry stays open; Ph17b: document
 * → Back to Home.
 */
@RunWith(AndroidJUnit4::class)
class TvBackLevelsTest {
    @Test
    fun backOneLevelAtATime() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            t.waitOutbox("big.mp4", "photo1.jpg")
            t.waitFocus("a card focused", 20_000) { t.current != null }

            // Home: Menu → Back closes the menu, not Ferry.
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open on home", 5_000) { TvMenu.open.value != null }
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("menu closed", 5_000) { TvMenu.open.value == null }
            Thread.sleep(500)
            assertTrue("still on Home", t.screen() is Screen.TvHome)
            var finishing = false
            sc.onActivity { finishing = it.isFinishing }
            assertTrue("Ferry still open", !finishing)

            // Player: Menu → Back → Zoom mode → Back → Back home.
            t.focusCard("videos", "big.mp4")
            t.ok("player") { it is Screen.TvPlayer }
            SendHelpers.waitUntil("playing", 30_000) { t.main { TvPlayerState.player?.isPlaying == true } }
            levels(t) { it is Screen.TvPlayer }

            // Viewer: the same three levels.
            t.focusCard("photos", "photo1.jpg")
            t.ok("viewer") { it is Screen.TvViewer }
            SendHelpers.waitUntil("photo1 shown", 10_000) { "photo1.jpg" in TvViewerState.shown }
            levels(t) { it is Screen.TvViewer }

            // Ph17b [PO9]: a document (PC-T's notes.txt, Documents row) → Menu → Back closes it → Back → Home.
            t.waitFocus("focus back on photos", 10_000) { t.current?.row == "photos" }
            t.press("down") { it?.row == "apps" }
            t.press("down") { it?.row == "documents" }
            t.ok("document") { it is Screen.TvDoc }
            SendHelpers.waitUntil("text shown", 15_000) { app.ferry.ui.reader.tv.TvDocState.lines > 0 }
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open on the document", 5_000) { TvMenu.open.value != null }
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("menu closed", 5_000) { TvMenu.open.value == null }
            Thread.sleep(500)
            assertTrue("Back on the menu stays on the document (${t.screen()})", t.screen() is Screen.TvDoc)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("document → Back → Home", 10_000) { t.screen() is Screen.TvHome }
        }
    }

    private fun levels(t: TvHelpers, onScreen: (Screen?) -> Boolean) {
        t.key(KeyEvent.KEYCODE_MENU)
        SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
        TvHelpers.pressRemote("back")
        SendHelpers.waitUntil("menu closed by Back", 5_000) { TvMenu.open.value == null }
        Thread.sleep(500)
        assertTrue("Back on the menu stays on the screen (${t.screen()})", onScreen(t.screen()))
        t.key(KeyEvent.KEYCODE_MENU)
        SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
        t.key(KeyEvent.KEYCODE_DPAD_CENTER) // Zoom
        SendHelpers.waitUntil("zoom mode", 5_000) { TvZoomEvidence.mode }
        TvHelpers.pressRemote("back")
        SendHelpers.waitUntil("zoom mode left by Back", 5_000) { !TvZoomEvidence.mode }
        Thread.sleep(500)
        assertTrue("Back in zoom mode stays on the screen (${t.screen()})", onScreen(t.screen()))
        TvHelpers.pressRemote("back")
        SendHelpers.waitUntil("Back → Home", 10_000) { t.screen() is Screen.TvHome }
    }
}
