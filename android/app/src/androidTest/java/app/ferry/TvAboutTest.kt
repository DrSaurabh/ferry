package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph19, A2, M25-C8, CP145): Menu › About on the TV home shows the About line with the running version
 * (`BuildConfig.VERSION_NAME`, "2.3.…") and the third-party notices; other keys do nothing while it shows; Back
 * closes it and leaves the TV home as it was.
 */
@RunWith(AndroidJUnit4::class)
class TvAboutTest {
    @Test
    fun aboutFromTheMenu() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            t.waitFocus("a card focused", 20_000) { t.current != null }
            val focus = t.current

            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            assertEquals(listOf("wrong", "about", "standby", "name"), TvMenu.openItems) // Ph29c (M243, B366)
            t.key(KeyEvent.KEYCODE_DPAD_DOWN)
            SendHelpers.waitUntil("About selected", 3_000) { TvMenu.selected.value == 1 }
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("About shown", 5_000) { TvMenu.aboutText != null }
            val text = TvMenu.aboutText!!
            Probe.record("tv_about", text)
            assertTrue("version 2.3.x in '$text'", text.contains("Ferry 2.3."))
            assertTrue(text, text.contains("© 2026 Saurabh Sawhney") && text.contains("MIT Licence") && text.contains("Built with Claude (Anthropic)"))
            assertTrue("notices", app.ferry.ui.common.About.notices(Probe.context).contains("Media3"))
            assertEquals("the menu closed", null, TvMenu.open.value)
            SendHelpers.settle()
            Shots.take("guide-tv-about")

            t.key(KeyEvent.KEYCODE_DPAD_RIGHT) // swallowed by the About panel
            Thread.sleep(500)
            assertTrue("About still shown", TvMenu.aboutText != null)
            assertEquals("the cards did not move under About", focus, t.current)

            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("About closed", 5_000) { TvMenu.aboutText == null && !TvMenu.about.value }
            assertTrue("still on the TV home", t.screen() is Screen.TvHome)
            assertTrue(SendHelpers.logged("dialog name=tv_about shown=1"))
            assertTrue(SendHelpers.logged("dialog name=tv_about choice=back"))
        }
    }
}
