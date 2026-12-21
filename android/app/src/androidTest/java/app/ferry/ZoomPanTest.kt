package app.ferry

import android.view.KeyEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvPlayerState
import app.ferry.ui.tv.TvStates
import app.ferry.ui.tv.TvViewerState
import app.ferry.ui.tv.TvZoomEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph17a, design §3, T7, M16, M22): zoom and pan with the remote, on PC-T's files.
 * Video (big.mp4): Menu → Zoom → ⏩ → state `zoom.level=1.5`, the picture's frame is scaled, playback goes on;
 * Back leaves zoom mode (still the player), Back again → Home.
 * Photo (photo1.jpg): Menu → Zoom → ⏩ ×2 → state `zoom.level=2`; Right pans (the photo stays); Back keeps the zoom and
 * shows "Zoom 2× · ☰ to change"; Right outside zoom mode = next photo → zoom back to 1×.
 */
@RunWith(AndroidJUnit4::class)
class ZoomPanTest {
    private fun level() = TvStates.hub.snapshot().zoom.level

    @Test
    fun zoomAndPan() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            t.waitOutbox("big.mp4", "photo1.jpg", "photo2.jpg")

            // ---- Video: zoom while playing.
            t.focusCard("videos", "big.mp4")
            t.ok("player") { it is Screen.TvPlayer }
            val host = checkNotNull(TvPlayerState.host)
            SendHelpers.waitUntil("playing", 30_000) { t.main { host.player.isPlaying } }
            SendHelpers.waitUntil("player state zoomable", 5_000) { TvStates.hub.snapshot().zoom.zoomable }
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            assertEquals("zoom", TvMenu.openItems.first()) // Ph29a: + frame / speed / loop rows (MenuOverlayTest)
            assertEquals("Zoom is focused first", 0, TvMenu.selected.value)
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("zoom mode", 5_000) { TvZoomEvidence.mode && TvMenu.open.value == null }
            t.key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            SendHelpers.waitUntil("video zoom 1.5 (${level()})", 5_000) { level() == 1.5 }
            val frameScale = t.main { host.view?.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)?.scaleX }
            assertEquals(1.5f, frameScale)
            Thread.sleep(1_500)
            assertTrue("playback goes on while zoomed", t.main { host.player.isPlaying })
            SendHelpers.waitUntil("state playing + zoom", 5_000) { TvStates.hub.snapshot().let { it.playing && it.zoom.level == 1.5 } }
            SendHelpers.settle()
            Shots.take("zoom-video-mode")
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("zoom mode left", 5_000) { !TvZoomEvidence.mode }
            assertTrue("Back in zoom mode stays in the player", t.screen() is Screen.TvPlayer)
            assertEquals(1.5, level(), 0.001)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }

            // ---- Photo: zoom 2×, pan, Back keeps it, next photo resets.
            t.focusCard("photos", "photo1.jpg")
            t.ok("viewer") { it is Screen.TvViewer }
            SendHelpers.waitUntil("photo1 shown", 10_000) { "photo1.jpg" in TvViewerState.shown }
            val i0 = TvViewerState.index
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("zoom mode", 5_000) { TvZoomEvidence.mode }
            t.key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            SendHelpers.waitUntil("1.5×", 5_000) { level() == 1.5 }
            t.key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            SendHelpers.waitUntil("state zoom.level=2 (${level()})", 5_000) { level() == 2.0 }
            val x0 = TvZoomEvidence.offsetX
            t.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            SendHelpers.waitUntil("panned right (offset ${TvZoomEvidence.offsetX})", 5_000) { TvZoomEvidence.offsetX < x0 - 1f }
            assertEquals("Right in zoom mode pans, not next photo", i0, TvViewerState.index)
            assertTrue("zoom-mode badge: ${TvZoomEvidence.badge}", TvZoomEvidence.badge?.contains("arrows move") == true)
            SendHelpers.settle()
            Shots.take("zoom-photo-mode")
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("zoom mode left", 5_000) { !TvZoomEvidence.mode }
            assertTrue("still the viewer", t.screen() is Screen.TvViewer)
            assertEquals(2.0, level(), 0.001)
            SendHelpers.waitUntil("badge 'Zoom 2× · ☰ to change' (${TvZoomEvidence.badge})", 5_000) { TvZoomEvidence.badge == "Zoom 2× · ☰ to change" }
            SendHelpers.settle()
            Shots.take("zoom-photo-badge")
            TvHelpers.pressRemote("right")
            val next = (i0 + 1) % TvViewerState.count // photo1.jpg is PC-T's last photo: Right wraps to the first
            SendHelpers.waitUntil("next photo ($i0 → $next, now ${TvViewerState.index})", 5_000) { TvViewerState.index == next }
            SendHelpers.waitUntil("zoom reset to 1×", 5_000) { level() == 1.0 && TvZoomEvidence.badge == null }
            assertTrue(SendHelpers.logged("zoom level=2 src=remote"))
            assertTrue(SendHelpers.logged("zoom level=1.5 src=remote"))
            Probe.record("zoom", "video and photo zoom ok")
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
        }
    }
}
