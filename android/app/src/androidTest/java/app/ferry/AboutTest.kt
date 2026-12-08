package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite (Ph19, A2, M25-C8, CP145): Settings › About shows "Ferry 2.1.… · © 2026 Saurabh Sawhney · MIT Licence ·
 * Built with Claude (Anthropic)" with the running version (`BuildConfig.VERSION_NAME`) and the third-party notices.
 */
@RunWith(AndroidJUnit4::class)
class AboutTest {
    private val d get() = SendHelpers.device

    @Test
    fun aboutFromSettings() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, app.ferry.ui.nav.Tab.More) // Ph23: Settings lives on the More tab
            sc.onActivity { it.nav!!.push(Screen.Settings) }
            PhoneNav.waitScreen(sc, Screen.Settings)
            PhoneNav.openAbout(sc)
            val want = "Ferry ${BuildConfig.VERSION_NAME} · © 2026 Saurabh Sawhney · MIT Licence · Built with Claude (Anthropic)"
            SendHelpers.waitUntil("About text on screen", 10_000) { d.hasObject(By.text(want)) }
            Probe.record("about_text", want)
            assertTrue("version 2.2.x: ${BuildConfig.VERSION_NAME}", BuildConfig.VERSION_NAME.startsWith("2.2."))
            assertTrue("notices shown", d.hasObject(By.textContains("Media3")))
            assertTrue("notices name the QR library", d.hasObject(By.textContains("Nayuki")))
            SendHelpers.settle()
            Shots.take("guide-about-phone")
            assertTrue(SendHelpers.logged("screen name=about"))
            assertTrue(SendHelpers.logged("tap id=settings.about"))
        }
    }
}
