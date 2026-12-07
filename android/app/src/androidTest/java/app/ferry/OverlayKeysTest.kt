package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.player.ResumeRule
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.common.InstallFlow
import app.ferry.ui.nav.Screen
import app.ferry.ui.overlay.OverlayHost
import app.ferry.ui.tv.CastSinkImpl
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvPlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite, Ph22b (B13, M215, design §1.8): the in-window overlays take the phone's keys (control API `key`, as the
 * phone's remote pad sends them) like the remote's — focus moves between the overlay's buttons, never out of the card,
 * a choice is made — every key is logged `key … src=phone focus=<overlay>` (B20), and a cast from the phone closes the
 * open overlay through its dismiss path (`dialog name=… choice=closed_by_cast`; Resume? keeps the saved position).
 * Runs before TvInstallTest (installs are not allowed yet, so Test.apk ends at the "allow installs" overlay).
 */
@RunWith(AndroidJUnit4::class)
class OverlayKeysTest {
    @Test
    fun resumeOverlayTakesPhoneKeysAndACastClosesIt() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        PhoneRemote.detailedLog(true)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            t.waitOutbox("big.mp4", "photo1.jpg")
            val big = t.vm.outbox.value!!.files.first { it.name == "big.mp4" }
            val key = ResumeRule.key(big.name, big.size, big.mtime)
            AppGraph.resume.save(key, 45_000, 600_000)
            t.focusCard("videos", "big.mp4")

            phone.key("ok")
            SendHelpers.waitUntil("Resume? open with Resume focused", 15_000) {
                phone.top() == "tv_resume" && TvPlayerState.resumeFocused && OverlayHost.focusedButton == "tv_player.resume"
            }
            SendHelpers.settle()
            Shots.take("ph22b-tv-resume-overlay")
            phone.key("down")
            SendHelpers.waitUntil("Start over focused", 5_000) { OverlayHost.focusedButton == "tv_player.start_over" }
            phone.key("right") // nothing beside it: the focus stays in the card (M215 (2))
            phone.key("down")
            assertEquals("tv_player.start_over", OverlayHost.focusedButton)
            assertEquals("tv_resume", phone.top())
            phone.key("up")
            SendHelpers.waitUntil("Resume focused again", 5_000) { OverlayHost.focusedButton == "tv_player.resume" }
            assertTrue("key-down logged with the overlay", SendHelpers.logged("key code=dpad_down src=phone focus=tv_resume"))
            assertTrue("release logged with repeat=", SendHelpers.logged("key code=dpad_up src=phone focus=tv_resume repeat=0"))
            val host = checkNotNull(TvPlayerState.host)
            assertFalse("the video waits for the answer", t.main { host.player.playWhenReady })

            phone.castPhoto()
            SendHelpers.waitUntil("Resume? closed by the cast", 15_000) { SendHelpers.logged("dialog name=tv_resume choice=closed_by_cast") }
            SendHelpers.waitUntil("cast on show, no overlay", 15_000) { CastSinkImpl.show.value != null && phone.top() == null }
            assertEquals("the saved position is unchanged (M233)", 45_000L, AppGraph.resume.get(key)?.posMs)
            phone.stopCast()
            SendHelpers.waitUntil("cast ended", 10_000) { CastSinkImpl.show.value == null }
            SendHelpers.waitUntil("home again", 10_000) { t.screen() is Screen.TvHome }
        }
    }

    @Test
    fun installAndAboutOverlaysTakePhoneKeys() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        PhoneRemote.detailedLog(true)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            t.waitOutbox("Test.apk", "photo1.jpg")
            t.waitFocus("first card focused", 20_000) { t.current != null }
            var downs = 0
            while (t.current?.row != "apps") {
                check(downs++ < 4) { "no Apps row below ${t.current}" }
                val row = t.current?.row
                phone.key("down")
                t.waitFocus("row below $row") { t.current != null && t.current?.row != row }
            }
            assertEquals("Test.apk", t.title)

            // OK → the download overlay, then (installs not allowed yet) "allow installs" with Open Settings focused.
            phone.key("ok")
            SendHelpers.waitUntil("allow-installs overlay", 120_000) { phone.top() == "install_allow" && InstallFlow.mainFocused }
            SendHelpers.settle()
            Shots.take("ph22b-tv-install-allow-overlay")
            assertTrue("the download overlay was shown", SendHelpers.logged("dialog name=tv_install shown=1"))
            phone.key("down")
            SendHelpers.waitUntil("Cancel focused", 5_000) { OverlayHost.focusedButton == "install_allow.cancel" }
            assertTrue(SendHelpers.logged("src=phone focus=install_allow"))
            phone.key("ok")
            SendHelpers.waitUntil("overlay closed by Cancel", 5_000) { phone.top() == null }
            assertTrue(SendHelpers.logged("dialog name=install_allow choice=cancel"))
            t.waitFocus("focus back on the card", 10_000) { t.title == "Test.apk" }

            // Menu › About by the phone's keys; a cast closes the About panel.
            phone.key("menu")
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            phone.key("right") // swallowed by the menu
            assertTrue(SendHelpers.logged("key code=dpad_right src=phone focus=tv_menu"))
            phone.key("down")
            phone.key("ok")
            SendHelpers.waitUntil("About shown", 5_000) { TvMenu.about.value }
            phone.key("right")
            assertTrue(SendHelpers.logged("key code=dpad_right src=phone focus=tv_about"))
            phone.castPhoto()
            SendHelpers.waitUntil("About closed by the cast", 15_000) { SendHelpers.logged("dialog name=tv_about choice=closed_by_cast") }
            assertFalse(TvMenu.about.value)
            Probe.record("ph22b_after_cast", "show=${CastSinkImpl.show.value != null}")
            phone.stopCast()
            SendHelpers.waitUntil("cast ended", 10_000) { CastSinkImpl.show.value == null }
        }
    }
}
