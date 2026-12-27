package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.cast.CastClient
import app.ferry.core.model.ControlRequest
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.reader.tv.TvBookState
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvStates
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 Ph56 (D§8.4–8.6, A3, LR1, LR2): every line of the reader's key table with the remote's keys, larger text with OK,
 * OK, the chapter list, Go to, the Menu, and what a phone sends: `next` while the bar is open, `fit` of an older one. On
 * Android 7.1 (TV mode), 9 and 11.
 */
@RunWith(AndroidJUnit4::class)
class TvReaderKeysTest {
    private lateinit var t: TvHelpers
    private lateinit var phone: PhoneRemote

    private fun at(what: String, part: Int, page: Int) = SendHelpers.waitUntil(
        "$what (part ${TvBookState.spine} page ${TvBookState.page}/${TvBookState.pages} ready ${TvBookState.ready})", 15_000,
    ) { TvBookState.ready && TvBookState.spine == part && TvBookState.page == page }

    private fun focus(what: String, f: String?) = SendHelpers.waitUntil("$what: $f (is ${TvBookState.bar?.focus})", 5_000) { TvBookState.bar?.focus == f }

    private fun size(z: Int) = SendHelpers.waitUntil("text $z % (is ${TvBookState.textZoom}, ready ${TvBookState.ready})", 15_000) { TvBookState.textZoom == z && TvBookState.ready }

    /** The keys through the phone (no emulator key loss); the remote's own path is used for the codes the phone hasn't. */
    private fun keys(vararg k: String) = k.forEach { phone.key(it) }

    @Test
    fun everyLineOfTheKeyTable() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        val key = EpubFixtures.install(PageFixtures.book())
        LaunchHelpers.launch().use { sc ->
            t = TvHelpers(sc)
            phone = PhoneRemote(t)
            val screen = Screen.TvBook("Pages.epub", "http://10.0.2.2:9/never-fetched.epub", key = key)
            t.push(screen)
            at("opened", 0, 0)
            SendHelpers.waitUntil("the first time: what OK does", 5_000) { AppGraph.prefs.readerHintSeen } // a frame after "ready"
            Thread.sleep(500) // the picture shows the page faded in; the hint stays for 5 s
            Shots.take("tv-reader-hint")

            // Reading: Right, Down, Fast-forward = next; Left, Up, Rewind = previous.
            var p = 0
            for (k in listOf("right", "down", "ff")) { keys(k); at("$k = next", 0, ++p) }
            for (k in listOf("left", "up", "rewind")) { keys(k); at("$k = previous", 0, --p) }
            t.key(KeyEvent.KEYCODE_DPAD_RIGHT) // and the remote's own
            at("the remote's Right", 0, 1)
            t.key(KeyEvent.KEYCODE_DPAD_LEFT)
            at("the remote's Left", 0, 0)

            // OK, OK = larger text (LR2).
            keys("ok")
            focus("the bar starts on A+", "larger")
            keys("ok")
            size(120)
            focus("still open", "larger")
            SendHelpers.settle()
            Shots.take("tv-reading-bar")
            keys("up", "down")
            focus("Up and Down do nothing", "larger")
            assertEquals("and turn no page", 0, TvBookState.page)
            keys("left", "ok")
            size(100)
            keys("left"); focus("the first button is the first", "smaller")
            keys("right", "right"); focus("Right", "chapters")
            keys("ff"); focus("Fast-forward moves, too", "goto")
            keys("right"); focus("the last is the last", "goto")
            // `next` of the phone turns the page although the bar has the arrows.
            assertEquals(CastClient.Answer.Applied, runBlocking { phone.client.controlV2(ControlRequest(ControlRequest.NEXT)) })
            at("the phone's next page", 0, 1)
            focus("the bar stays", "goto")
            keys("back"); focus("Back closes the bar", null)
            assertTrue("and stays in the book", t.screen() is Screen.TvBook)

            // Chapters: the current one has the focus; OK goes there.
            keys("ok", "right", "ok"); focus("the list", "chapter:0")
            SendHelpers.settle()
            Shots.take("tv-reader-chapters")
            keys("down", "down", "up", "down")
            focus("Down and Up", "chapter:2")
            keys("back"); focus("Back: to the bar", "chapters")
            keys("ok", "down", "down", "ok")
            at("the third chapter", 2, 0)
            focus("the bar is gone", null)
            keys("ok", "right", "ok"); focus("now the third is the current one", "chapter:2")
            keys("up", "up", "ok")
            at("the first again", 0, 0)

            // Go to: 1 % a press, OK goes, Back doesn't.
            keys("ok", "right", "right", "ok"); focus("the slider", "goto:0")
            keys("right", "right"); focus("1 % each", "goto:2")
            SendHelpers.settle()
            Shots.take("tv-reader-goto")
            keys("back"); focus("Back: to the bar", "goto")
            at("nothing has moved", 0, 0)
            keys("ok", "right", "right", "right", "right", "right", "right", "right", "ok")
            SendHelpers.waitUntil("about 7 % (is ${TvBookState.reader?.percent})", 10_000) { TvBookState.ready && TvBookState.reader?.percent in 5..8 }

            // Menu: Text size and Chapters, as well.
            t.main { TvMenu.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU)) }
            SendHelpers.waitUntil("menu", 5_000) { TvMenu.open.value != null }
            assertEquals(listOf("text_size", "chapters", "wrong", "about"), TvMenu.openItems)
            keys("right"); size(120)
            keys("down", "ok")
            SendHelpers.waitUntil("menu closed", 5_000) { TvMenu.open.value == null }
            focus("the list from the Menu", "chapter:0")
            keys("back", "back"); focus("closed", null)

            // LR1: `fit` of an older phone is 100 %.
            assertEquals(1.2, TvStates.hub.snapshot().zoom.level, 0.001)
            runBlocking { phone.client.controlV2(ControlRequest(ControlRequest.ZOOM, zoom = "fit")) }
            size(100)

            // Back leaves, the place is kept.
            val place = listOf(TvBookState.spine, TvBookState.page)
            keys("back")
            SendHelpers.waitUntil("left", 10_000) { t.screen() !is Screen.TvBook && !TvBookState.isOpen }
            t.push(screen)
            at("opened at its place", place[0], place[1])
            assertFalse(TvBookState.bar!!.open)
            keys("back")
            SendHelpers.waitUntil("left again", 10_000) { !TvBookState.isOpen }
            assertTrue(SendHelpers.logged("tap id=reader.size_120"))
            assertTrue(SendHelpers.logged("book event=chapter"))
            assertTrue(SendHelpers.logged("book event=goto pct=7"))
        }
    }

    /** D§8.8: with the device's animations on a turn slides, and the first ones are timed; a held key doesn't slide. */
    @Test
    fun aTurnSlidesAndIsTimed() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        val was = SendHelpers.shell("settings get global animator_duration_scale").trim()
        SendHelpers.shell("settings put global animator_duration_scale 1")
        try {
            Thread.sleep(1_000)
            val key = EpubFixtures.install(PageFixtures.book())
            LaunchHelpers.launch().use { sc ->
                t = TvHelpers(sc)
                t.push(Screen.TvBook("Pages.epub", "http://10.0.2.2:9/never-fetched.epub", key = key))
                at("opened", 0, 0)
                app.ferry.ui.reader.PageSlide.timed = 0
                fun x() = TvBookState.reader!!.web!!.scrollX
                val step = t.main { TvBookState.reader!!.next("test"); x() }
                assertEquals("it has only started to move", 0, step)
                SendHelpers.waitUntil("timed", 5_000) { SendHelpers.logged("book event=turn slowest_ms=") }
                Thread.sleep(300)
                val one = t.main { x() }
                assertTrue("one page on: $one", one > 0)
                // Two quick turns: the second starts where the first was going.
                t.main { TvBookState.reader!!.next("test"); TvBookState.reader!!.next("test") }
                Thread.sleep(800)
                assertTrue("three pages on: ${t.main { x() }} of ${3 * one}", Math.abs(t.main { x() } - 3 * one) <= 2)
                val held = t.main { TvBookState.reader!!.next("test", held = true); x() }
                assertTrue("held: at once", Math.abs(held - 4 * one) <= 2)
                t.pop()
                SendHelpers.waitUntil("left", 10_000) { !TvBookState.isOpen }
            }
        } finally {
            SendHelpers.shell("settings put global animator_duration_scale ${was.toFloatOrNull() ?: 0f}")
        }
    }
}
