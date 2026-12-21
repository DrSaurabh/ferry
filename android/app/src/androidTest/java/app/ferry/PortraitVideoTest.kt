package app.ferry

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvPlayerState
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph17a, B3 TV, M2, CP120, CP135). **Proves the layout on the emulator, not B3 on the stick**: the emulator's
 * software decoder and GPU are not the Fire TV Stick's, so whether the stick draws portrait videos upright is judged
 * from the first real-stick log (`play event=first_frame rotation= unapplied= view=`, M2).
 * PC-D's portrait.mp4 (coded 640x360, rotation tag 90) → the player's picture frame is taller than wide, and the
 * first-frame line names the rotation.
 */
@RunWith(AndroidJUnit4::class)
class PortraitVideoTest {
    @Test
    fun portraitVideoStandsUpright() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        val pcD = Probe.arg("pcD", "10.0.2.2:18770")
        AppGraph.prefs.manual = HostPort.parse(pcD)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitUntil("connected to PC-D", 30_000) {
                (AppGraph.connection.state.value as? ConnectionState.Connected)?.api?.base?.toString()?.endsWith(":18770") == true
            }
            val t = TvHelpers(sc)
            t.waitOutbox("portrait.mp4")
            t.focusCard("videos", "portrait.mp4") // Ph28a: from "Browse PC" Down to the Videos row
            // Ph29a: PC-D's Videos row also has frame-counter.mp4 (before portrait.mp4 by name)
            t.waitFocus("portrait.mp4 focused", 20_000) { t.current?.row == "videos" && t.title == "portrait.mp4" }
            t.ok("player") { it is Screen.TvPlayer }
            val host = checkNotNull(TvPlayerState.host)
            SendHelpers.waitUntil("first frame logged", 30_000) { SendHelpers.logged("play event=first_frame") }
            SendHelpers.waitUntil("picture frame laid out", 10_000) {
                t.main { host.view?.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)?.let { it.width > 0 && it.height > 0 } == true }
            }
            Thread.sleep(500)
            val (w, h) = t.main {
                val f = checkNotNull(host.view?.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame))
                f.width to f.height
            }
            val line = AppGraph.ringLog.snapshot().lastOrNull { "play event=first_frame" in it }
            Probe.record("portrait", "frame ${w}x$h; $line; rotation=${host.firstFrameRotation}")
            SendHelpers.settle()
            Shots.take("portrait-video")
            assertTrue("first-frame line has rotation=: $line", line?.contains("rotation=") == true)
            assertTrue("portrait frame on the emulator: ${w}x$h", w < h)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
        }
    }
}
