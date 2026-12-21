package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.ControlV3
import app.ferry.core.model.ControlRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.PlayerHost
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvPlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * TV suite (Ph29a, R22, M210, M228): frame steps on the 30 fps frame-counter clip. **Primary assert** [PO221]: the PTS
 * the player reports through `setVideoFrameMetadataListener` after each step moves by exactly one frame interval
 * (33.3 ms) forward and back, and every step writes `frame dir= ms=`; the picture itself is only shot (the counter
 * on it is the human check). Then the remote path: Menu › Frame by frame → badge, → = one frame, Back leaves it.
 */
@RunWith(AndroidJUnit4::class)
class FrameStepTest {
    private fun step(t: TvHelpers, host: PlayerHost, before: Int, press: () -> Unit): Long {
        press()
        SendHelpers.waitUntil("step ${before + 1} done", 10_000) { host.stepPts.size > before }
        return host.stepPts[before]
    }

    private fun assertOneFrame(what: String, from: Long, to: Long, dir: Int) {
        val d = to - from
        Probe.record("frame_delta", "$what: $from → $to = $d µs")
        assertTrue("$what: moved $d µs, want one frame ${dir * PlayerV3Helpers.FRAME_US} ± 3 ms", abs(d - dir * PlayerV3Helpers.FRAME_US) <= 3_000)
    }

    @Test
    fun stepsMoveExactlyOneFrame() {
        val h = PlayerV3Helpers()
        h.withClip { t, host, _ ->
            Thread.sleep(3_000) // a few seconds in, so back steps stay inside the clip
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlRequest.PAUSE)))
            h.waitState("paused") { !it.playing }
            // the first step pauses and starts from the frame on show; every later one must move one interval
            var last = step(t, host, 0) { assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlV3.FRAME, dir = 1))) }
            for (i in 1..4) {
                val now = step(t, host, i) { h.ctl(ControlRequest(ControlV3.FRAME, dir = 1)) }
                assertOneFrame("forward $i", last, now, 1)
                last = now
            }
            for (i in 5..7) {
                val now = step(t, host, i) { h.ctl(ControlRequest(ControlV3.FRAME, dir = -1)) }
                assertOneFrame("back ${i - 4}", last, now, -1)
                last = now
            }
            h.waitState("frame_ms 33") { it.frameMs == 33L }
            val lines = AppGraph.ringLog.snapshot().filter { "frame dir=" in it }
            Probe.record("frame_lines", lines.joinToString("\n"))
            assertTrue("8 frame lines with ms=: $lines", lines.size >= 8 && lines.all { " ms=" in it })
            assertTrue("still paused", !t.main { host.player.playWhenReady })
            SendHelpers.settle()
            Shots.take("tv-frame-step") // pixel sample: the counter on the picture (logged only, PO221)

            // ---- M228: Menu › Frame by frame on the remote.
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            val at = TvMenu.openItems.indexOf("frame")
            repeat(at) { i ->
                t.key(KeyEvent.KEYCODE_DPAD_DOWN)
                SendHelpers.waitUntil("row ${i + 1}", 3_000) { TvMenu.selected.value == i + 1 }
            }
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("frame mode", 5_000) { t.main { host.frameMode.value } && TvMenu.open.value == null }
            SendHelpers.waitUntil("frame badge", 5_000) { TvPlayerState.frameBadge != null }
            SendHelpers.settle()
            Shots.take("tv-frame-mode")
            val n = host.stepPts.size
            val now = step(t, host, n) { t.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
            assertOneFrame("remote →", last, now, 1)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("frame mode left, player stays", 5_000) { !t.main { host.frameMode.value } && t.screen() is Screen.TvPlayer }
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
        }
    }
}
