package app.ferry

import android.view.View
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvPlayerState
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph17a, U8, M24, H67): the TV player's view has no settings button (`exo_settings`) and draws on a
 * TextureView; the controller shown with Up is the one without it.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class NoSettingsButtonTest {
    @Test
    fun playerHasNoSettingsButton() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            t.waitOutbox("big.mp4")
            t.focusCard("videos", "big.mp4")
            t.ok("player") { it is Screen.TvPlayer }
            val host = checkNotNull(TvPlayerState.host)
            SendHelpers.waitUntil("playing", 30_000) { t.main { host.player.isPlaying } }
            TvHelpers.pressRemote("up")
            SendHelpers.waitUntil("controller", 5_000) { TvPlayerState.controllerVisible }
            val (settings, surface, progress) = t.main {
                val v = checkNotNull(host.view)
                Triple(
                    v.findViewById<View>(androidx.media3.ui.R.id.exo_settings),
                    v.videoSurfaceView,
                    v.findViewById<View>(androidx.media3.ui.R.id.exo_progress),
                )
            }
            Probe.record("player_view", "settings=$settings surface=${surface?.javaClass?.simpleName} progress=$progress")
            assertNull("no settings button in the TV player", settings)
            assertNotNull("the controller is there (progress bar)", progress)
            assertTrue("TextureView (H67), was ${surface?.javaClass?.name}", surface is TextureView)
            Thread.sleep(400)
            Shots.take("player-no-settings")
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
        }
    }
}
