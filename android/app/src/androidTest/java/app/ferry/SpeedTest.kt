package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.ControlV3
import app.ferry.core.model.ControlRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvPlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph29a, R23, M219(4)): `speed {value}` sets the player's speed (read back), the state reports it, the chip
 * shows "1.5×" while ≠ 1, and the video really advances faster; a value outside the list is a 400; Menu › Speed with
 * ←/→ changes it on the remote. (No passthrough on the emulator: `ignored:passthrough` is a JVM rule, SpeedRulesTest.)
 */
@RunWith(AndroidJUnit4::class)
class SpeedTest {
    @Test
    fun speedChangesAndShows() {
        val h = PlayerV3Helpers()
        h.withClip { t, host, _ ->
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlV3.SPEED, value = 1.5)))
            h.waitState("speed 1.5") { it.speed == 1.5 }
            assertEquals(1.5f, t.main { host.player.playbackParameters.speed })
            SendHelpers.waitUntil("chip 1.5×", 5_000) { TvPlayerState.speedChip == "1.5×" }
            assertTrue(SendHelpers.logged("speed value=1.5 result=applied"))
            SendHelpers.settle()
            Shots.take("tv-speed")
            // the video advances ~1.5 s per second (loose bounds: the emulator stutters)
            val p0 = t.main { host.player.currentPosition }
            Thread.sleep(2_000)
            val p1 = t.main { host.player.currentPosition }
            Probe.record("speed_advance", "${p1 - p0} ms in 2 s")
            assertTrue("faster than 1×: ${p1 - p0} ms in 2 s", p1 - p0 > 2_300 || p1 < p0) // p1 < p0: clip ended/looped
            assertEquals("2.5 is not a speed: 400", CastClient.Answer.OldTv, h.ctl(ControlRequest(ControlV3.SPEED, value = 2.5)))

            // ---- Menu › Speed, ← on the row: 1.5 → 1.25.
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            val at = TvMenu.openItems.indexOf("play_speed")
            repeat(at) { i ->
                t.key(KeyEvent.KEYCODE_DPAD_DOWN)
                SendHelpers.waitUntil("row ${i + 1}", 3_000) { TvMenu.selected.value == i + 1 }
            }
            t.key(KeyEvent.KEYCODE_DPAD_LEFT)
            h.waitState("speed 1.25 from the remote") { it.speed == 1.25 }
            assertTrue("menu stays open", TvMenu.open.value != null)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("menu closed", 5_000) { TvMenu.open.value == null }
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlV3.SPEED, value = 1.0)))
            h.waitState("speed 1") { it.speed == 1.0 }
            SendHelpers.waitUntil("no chip at 1×", 5_000) { TvPlayerState.speedChip == null }
        }
    }
}
