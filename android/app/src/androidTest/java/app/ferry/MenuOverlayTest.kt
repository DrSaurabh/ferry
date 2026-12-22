package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvPlayerState
import app.ferry.ui.tv.TvViewerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph17a, M22, L4): the Menu's items per screen and "Something's wrong" → a `wrong screen=` line + "Noted".
 * Home: [wrong, about], the cards don't move while it is open; player: [zoom, wrong, about]; viewer: [zoom, speed,
 * shuffle, date, wrong, about], Speed changes the interval and the menu stays open. Ph19 (CP145 [E5]): About is the
 * last item everywhere (adapted: on Home, Down now highlights About, so Up returns to Something's wrong).
 */
@RunWith(AndroidJUnit4::class)
class MenuOverlayTest {
    private fun openMenu(t: TvHelpers) {
        t.key(KeyEvent.KEYCODE_MENU)
        SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
    }

    @Test
    fun menuPerScreen() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        AppGraph.prefs.slideshowSeconds = 5
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            t.waitOutbox("big.mp4", "photo1.jpg")
            t.waitFocus("a card focused", 20_000) { t.current != null }

            // ---- Home: Something's wrong only; Down does not move the cards underneath.
            val focus = t.current
            openMenu(t)
            assertEquals(listOf("wrong", "about", "standby"), TvMenu.openItems) // Ph29c (M243, B366)
            t.key(KeyEvent.KEYCODE_DPAD_DOWN)
            SendHelpers.waitUntil("About selected", 3_000) { TvMenu.selected.value == 1 }
            Thread.sleep(500)
            assertEquals("the menu takes the keys", focus, t.current)
            SendHelpers.settle()
            Shots.take("menu-home")
            t.key(KeyEvent.KEYCODE_DPAD_UP)
            SendHelpers.waitUntil("Something's wrong selected", 3_000) { TvMenu.selected.value == 0 }
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("Noted", 5_000) { TvMenu.notedShown }
            assertEquals(null, TvMenu.open.value)
            SendHelpers.settle()
            Shots.take("menu-noted")
            assertTrue(SendHelpers.logged("wrong screen=tv_home"))
            assertTrue(t.screen() is Screen.TvHome)

            // ---- Player: Zoom, Something's wrong.
            t.focusCard("videos", "big.mp4")
            t.ok("player") { it is Screen.TvPlayer }
            SendHelpers.waitUntil("playing", 30_000) { t.main { TvPlayerState.player?.isPlaying == true } }
            openMenu(t)
            // Ph29a (M228, R23, R24): Frame by frame, Speed, Loop rows before Something's wrong.
            assertEquals(listOf("zoom", "frame", "play_speed", "loop_start", "loop_end", "loop_clear", "wrong", "about"), TvMenu.openItems)
            SendHelpers.settle()
            Shots.take("menu-player")
            val wrongAt = TvMenu.openItems.indexOf("wrong")
            repeat(wrongAt) { i ->
                t.key(KeyEvent.KEYCODE_DPAD_DOWN)
                SendHelpers.waitUntil("row ${i + 1} selected", 3_000) { TvMenu.selected.value == i + 1 }
            }
            SendHelpers.waitUntil("Something's wrong selected", 3_000) { TvMenu.selected.value == wrongAt }
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("wrong logged on the player", 5_000) { SendHelpers.logged("wrong screen=tv_player") }
            assertTrue("OK on the menu did not pause the video", t.main { TvPlayerState.player?.playWhenReady == true })
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }

            // ---- Viewer: Zoom, Speed, Shuffle, Date, Something's wrong; Speed 5 → 10 s, menu stays open.
            t.focusCard("photos", "photo1.jpg")
            t.ok("viewer") { it is Screen.TvViewer }
            SendHelpers.waitUntil("photo1 shown", 10_000) { "photo1.jpg" in TvViewerState.shown }
            openMenu(t)
            assertEquals(listOf("zoom", "speed", "shuffle", "date", "wrong", "about"), TvMenu.openItems)
            t.key(KeyEvent.KEYCODE_DPAD_DOWN)
            SendHelpers.waitUntil("Speed selected", 3_000) { TvMenu.selected.value == 1 }
            val before = TvViewerState.intervalMs
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("interval changed from $before (${TvViewerState.intervalMs})", 5_000) { TvViewerState.intervalMs == 10_000L }
            assertTrue("the menu stays open after Speed", TvMenu.open.value != null)
            SendHelpers.settle()
            Shots.take("menu-viewer")
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("menu closed", 5_000) { TvMenu.open.value == null }
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
        }
    }
}
