package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.cast.CastPhase
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CastState
import app.ferry.core.model.ControlRequest
import app.ferry.probe.Probe
import app.ferry.ui.tv.CastSinkImpl
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph18 (M17, M25-C4, P14): a phone cast ends by itself once nothing plays and nothing was sent for the idle limit
 * (debug `CAST_IDLE_MS` = 5 s instead of 10 min): the phone first sends `stop` (the TV goes home), then the service
 * ends with `svc.stop reason=idle`. A playing slideshow is never idle.
 */
@RunWith(AndroidJUnit4::class)
class CastIdleTest {
    private val phone get() = AppGraph.casting.session.value

    @Test
    fun idleCastStopsTheTvThenTheService() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        CastHelpers.launchLoopback(idleMs = 5_000).use { sc ->
            CastHelpers.startCast(sc, CastRequest.PHOTOS, listOf("CAST_1.jpg", "CAST_2.jpg", "CAST_3.jpg"))
            SendHelpers.waitUntil("phone session playing", 15_000) { phone?.phase == CastPhase.Playing }
            // Playing for longer than the limit (two 10 s polls while no controller is visible): not idle.
            Thread.sleep(22_000)
            assertEquals("a playing slideshow is never idle", CastPhase.Playing, phone?.phase)
            assertTrue(CastHelpers.serviceRunning())
            // Pause from the phone (a command: the clock restarts), then nothing: idle after the limit.
            runBlocking { assertTrue(AppGraph.casting.control(ControlRequest(ControlRequest.PAUSE))) }
            SendHelpers.waitUntil("paused on the TV", 5_000) { !CastHelpers.tv.playing }
            val pausedAt = System.currentTimeMillis()
            SendHelpers.waitUntil("session ends by itself", 40_000) { phone?.phase == CastPhase.Ended }
            Probe.record("cast_idle_after_ms", System.currentTimeMillis() - pausedAt)
            assertEquals("idle is not a problem", null, phone?.problem)
            SendHelpers.waitUntil("TV got stop and went home", 10_000) {
                CastSinkImpl.received.any { it == "control stop" } && CastSinkImpl.show.value == null && CastHelpers.tv.kind == CastState.IDLE
            }
            SendHelpers.waitUntil("CastService gone", 15_000) { !CastHelpers.serviceRunning() }
            SendHelpers.waitUntil("svc.stop reason=idle logged", 5_000) { SendHelpers.logged("svc.stop name=cast reason=idle") }
            assertTrue("ctl.ack for the pause", SendHelpers.logged("ctl.ack") && SendHelpers.logged("result=applied"))
            Probe.record("cast_received", CastSinkImpl.received.toList())
        }
    }
}
