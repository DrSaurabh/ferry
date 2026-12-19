package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.KeepScreenOn
import app.ferry.ui.tv.RowFocus
import app.ferry.ui.tv.TvViewerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite class 4 (plan §4.14) [T3] [A20]: with the slideshow set to 3 s, OK on "▶ Slideshow" starts it; it advances
 * on its own about every 3 s; Right/Left change the photo; `broken.jpg` shows "Can't show this photo" and the
 * slideshow moves on; OK pauses (no advance for > 3 s) and resumes. Back → focus on the Slideshow card again; OK on
 * a photo card opens the viewer at that photo, paused (it does not advance).
 */
@RunWith(AndroidJUnit4::class)
class TvSlideshowTest {
    @Test
    fun slideshowAdvancesSkipsBrokenAndViewerStaysPut() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        AppGraph.prefs.slideshowSeconds = 3
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            val names = listOf("photo1.jpg", "photo2.jpg", "photo3.jpg", "photo4.jpg", "photo5.jpg", "broken.jpg")
            t.waitOutbox(*names.toTypedArray())
            t.waitFocus("a card focused", 20_000) { t.current != null }
            while (t.current?.row != "photos") { // Ph28a: PC row (Browse PC), Videos, then Photos
                val r = t.current?.row
                check(r == "pc" || r == "videos") { "no Photos row below ${t.describe()}" }
                t.press("down") { it != null && it.row != r }
            }
            t.focusFirstInRow()
            assertEquals(RowFocus("photos", 0), t.current)
            val slideshowCard = t.title!!
            assertTrue("first Photos card is the Slideshow card: $slideshowCard", slideshowCard.contains("6"))

            t.ok("slideshow shown") { it is Screen.TvViewer }
            val s = t.screen() as Screen.TvViewer
            assertTrue(s.slideshow)
            assertEquals(6, s.photos.size)
            SendHelpers.waitUntil("viewer open", 5_000) { TvViewerState.open && TvViewerState.playing }
            SendHelpers.waitUntil("screen pinned on while the slideshow runs (O4)", 5_000) { KeepScreenOn.pinnedNow == 1 }

            // Auto-advance about every 3 s: each automatic move comes ~3 s after the move to the photo it leaves.
            SendHelpers.waitUntil("two automatic advances", 30_000) { TvViewerState.moves.count { it.how == "auto" } >= 2 }
            val moves = TvViewerState.moves.toList()
            val gaps = moves.indices.filter { it > 0 && moves[it].how == "auto" }.map { moves[it].atMs - moves[it - 1].atMs }
            Probe.record("slideshow_moves", moves)
            Probe.record("slideshow_auto_gaps_ms", gaps)
            assertTrue("auto-advance gaps $gaps ms should be about 3 s", gaps.size >= 2 && gaps.all { it in 2_500..4_500 })

            // broken.jpg: the message, then the slideshow moves on.
            // broken.jpg may come first (row order) and be past by now: wait for its message on screen (the slideshow
            // loops, so it comes round again within one pass of 6 × 3 s).
            SendHelpers.waitUntil("broken.jpg message shown", 40_000) {
                TvViewerState.messageVisible && TvViewerState.name == "broken.jpg"
            }
            SendHelpers.waitText(Probe.context.getString(R.string.cant_show_photo), 1_800)
            SendHelpers.settle()
            Shots.take("tv-slideshow-broken")
            SendHelpers.waitUntil("moved on past broken.jpg", 6_000) { TvViewerState.name != "broken.jpg" }
            assertTrue(TvViewerState.moves.any { it.how == "skip" && it.index == (s.photos.indexOfFirst { p -> p.name == "broken.jpg" } + 1) % 6 })
            assertFalse("broken.jpg never decoded", "broken.jpg" in TvViewerState.shown)

            // Right / Left.
            val i0 = TvViewerState.index
            SendHelpers.device.pressDPadRight()
            SendHelpers.waitUntil("Right → next photo", 2_000) { TvViewerState.index == (i0 + 1) % 6 }
            SendHelpers.waitUntil("overlay shown", 2_000) { TvViewerState.overlayVisible }
            Thread.sleep(500)
            Shots.take("tv-slideshow-overlay")
            val i1 = TvViewerState.index
            SendHelpers.device.pressDPadLeft()
            SendHelpers.waitUntil("Left → previous photo", 2_000) { TvViewerState.index == (i1 + 5) % 6 }
            Probe.record("slideshow_keys", "$i0 → right → $i1 → left → ${TvViewerState.index}")

            // OK pauses (no move for 5 s > 3 s), OK resumes.
            SendHelpers.device.pressDPadCenter()
            SendHelpers.waitUntil("paused", 2_000) { !TvViewerState.playing }
            SendHelpers.waitUntil("not pinned while paused (O4)", 2_000) { KeepScreenOn.pinnedNow == 0 }
            var stillOn = false
            sc.onActivity { a -> stillOn = KeepScreenOn.isOn(a) }
            assertTrue("a pause keeps the screen on for the next 30 min only", stillOn)
            val pausedAt = TvViewerState.index
            val movesAtPause = TvViewerState.moves.size
            Thread.sleep(5_000)
            assertEquals("no advance while paused", movesAtPause, TvViewerState.moves.size)
            assertEquals(pausedAt, TvViewerState.index)
            SendHelpers.device.pressDPadCenter()
            SendHelpers.waitUntil("playing again", 2_000) { TvViewerState.playing }
            SendHelpers.waitUntil("advances again after resume", 8_000) { TvViewerState.moves.size > movesAtPause }
            SendHelpers.waitUntil("pinned again", 2_000) { KeepScreenOn.pinnedNow == 1 }

            // Audit O8 (H6): Up / Down change the seconds per photo (3 → 5 → 10) and the TV remembers it.
            assertEquals(3_000L, TvViewerState.intervalMs)
            SendHelpers.device.pressDPadUp()
            SendHelpers.waitUntil("Up → 5 s", 2_000) { TvViewerState.intervalMs == 5_000L }
            assertEquals(5, AppGraph.prefs.slideshowSeconds)
            SendHelpers.waitUntil("overlay shown", 2_000) { TvViewerState.overlayVisible }
            Thread.sleep(400)
            Shots.take("tv-slideshow-interval")
            SendHelpers.device.pressDPadUp()
            SendHelpers.waitUntil("Up → 10 s", 2_000) { TvViewerState.intervalMs == 10_000L }
            SendHelpers.device.pressDPadUp()
            Thread.sleep(500)
            assertEquals("10 s is the longest", 10_000L, TvViewerState.intervalMs)
            SendHelpers.device.pressDPadDown()
            SendHelpers.waitUntil("Down → 5 s", 2_000) { TvViewerState.intervalMs == 5_000L }
            SendHelpers.device.pressDPadDown()
            SendHelpers.waitUntil("Down → 3 s", 2_000) { TvViewerState.intervalMs == 3_000L }
            assertEquals(3, AppGraph.prefs.slideshowSeconds)
            Probe.record("slideshow_interval_keys", "3 → up 5 → up 10 → up 10 → down 5 → down 3")

            // Back → focus on the Slideshow card; OK on a photo → viewer at that photo, paused.
            SendHelpers.device.pressBack()
            SendHelpers.waitUntil("home again", 10_000) { t.screen() is Screen.TvHome }
            t.waitFocus("focus back on the Slideshow card") { t.current == RowFocus("photos", 0) }
            t.press("right") { it == RowFocus("photos", 1) }
            if (t.title == "broken.jpg") t.press("right") { it == RowFocus("photos", 2) }
            val photo = t.title!!
            t.ok("viewer shown") { it is Screen.TvViewer }
            val v = t.screen() as Screen.TvViewer
            assertFalse("a photo card opens the viewer, not the slideshow", v.slideshow)
            assertEquals(photo, v.photos[v.start].name)
            SendHelpers.waitUntil("viewer shows $photo", 10_000) { photo in TvViewerState.shown }
            assertEquals("a single photo does not pin the screen on (O4)", 0, KeepScreenOn.pinnedNow)
            val before = TvViewerState.intervalMs
            SendHelpers.device.pressDPadUp() // not a slideshow: Up only shows the overlay
            Thread.sleep(400)
            assertEquals(before, TvViewerState.intervalMs)
            Thread.sleep(4_000)
            assertEquals("the viewer does not advance by itself", photo, TvViewerState.name)
            SendHelpers.settle()
            Shots.take("tv-viewer")
            SendHelpers.device.pressDPadRight()
            SendHelpers.waitUntil("Right in the viewer → next", 2_000) { TvViewerState.name != photo }
            SendHelpers.device.pressBack()
            SendHelpers.waitUntil("home again", 10_000) { t.screen() is Screen.TvHome }
        }
    }

    /**
     * Ph17b (T10): Menu → Shuffle → the slideshow walks every photo once before any repeats (the 6 photos of PC-T,
     * broken.jpg skipped after its message); Menu → Date → the date line shows; the cross-fade is ≤ 300 ms.
     */
    @Test
    fun shuffleAndDateLineFromTheMenu() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        AppGraph.prefs.slideshowSeconds = 3
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            t.waitOutbox("photo1.jpg", "photo5.jpg", "broken.jpg")
            t.waitFocus("a card focused", 20_000) { t.current != null }
            t.press("down") { it?.row == "photos" }
            t.focusFirstInRow()
            t.ok("slideshow shown") { it is Screen.TvViewer }
            SendHelpers.waitUntil("slideshow playing", 5_000) { TvViewerState.open && TvViewerState.playing }
            assertTrue("cross-fade ≤ 300 ms (T10)", app.ferry.ui.tv.CROSSFADE_MS <= 300)

            // Menu: Zoom, Speed, Shuffle, Date, Something's wrong → Shuffle (2 down), OK; Date (1 down), OK.
            t.key(android.view.KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { app.ferry.ui.tv.TvMenu.open.value != null }
            t.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            t.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            SendHelpers.waitUntil("Shuffle selected", 3_000) { app.ferry.ui.tv.TvMenu.selected.value == 2 }
            t.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("shuffle on", 5_000) { TvViewerState.shuffle }
            t.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            SendHelpers.waitUntil("Date selected", 3_000) { app.ferry.ui.tv.TvMenu.selected.value == 3 }
            t.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("date line on", 5_000) { TvViewerState.dateLine }
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("menu closed", 5_000) { app.ferry.ui.tv.TvMenu.open.value == null }
            SendHelpers.waitUntil("date line shown (${TvViewerState.dateShown})", 10_000) { TvViewerState.dateShown != null }
            Probe.record("date_line", TvViewerState.dateShown)
            SendHelpers.settle()
            Shots.take("tv-slideshow-date-line")

            // One full round from the photo on screen when shuffle was switched on: the next 5 photos are the other 5,
            // none twice (B178; a window not aligned to that start may span two rounds).
            val startIndex = TvViewerState.shuffleFrom
            val at = TvViewerState.shuffleAtMs
            fun shuffled() = TvViewerState.moves.filter { it.atMs >= at && (it.how == "auto" || it.how == "skip") }
            SendHelpers.waitUntil("5 shuffled moves (${TvViewerState.moves})", 40_000) { shuffled().size >= 5 }
            val round = shuffled().take(5).map { it.index }
            Probe.record("shuffle_round", "start=$startIndex then $round")
            assertEquals("every photo once before any repeats: start=$startIndex round=$round", 6, (listOf(startIndex) + round).toSet().size)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home again", 10_000) { t.screen() is Screen.TvHome }
        }
    }
}
