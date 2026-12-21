package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.ControlV3
import app.ferry.core.model.ControlRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph29a, R21 TV side, design §5.3): absolute `zoom {level}` (continuous, clamped to the view's 1–4×; out of
 * range → 400) and `volume {level}` (clamped to the TV's max; a fixed volume answers its reason); state v3 reports
 * `zoom {level, min, max, kind}`.
 */
@RunWith(AndroidJUnit4::class)
class ZoomVolumeV3Test {
    @Test
    fun absoluteZoomAndVolume() {
        val h = PlayerV3Helpers()
        h.withClip { _, _, _ ->
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlRequest.ZOOM, level = 2.3)))
            h.waitState("zoom 2.3, view 1–4") {
                it.zoom.level in 2.29..2.31 && it.zoom.kind == ControlV3.ZOOM_KIND_VIEW && it.zoom.min == 1.0 && it.zoom.max == 4.0
            }
            assertTrue(SendHelpers.logged("zoom level=2.3 src=phone"))
            SendHelpers.settle()
            Shots.take("tv-zoom-level")
            assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlRequest.ZOOM, level = 0.9))) // books' range: the view clamps
            h.waitState("zoom clamped to 1") { it.zoom.level == 1.0 }
            assertEquals("out of range = 400 (OldTv)", CastClient.Answer.OldTv, h.ctl(ControlRequest(ControlRequest.ZOOM, level = 9.0)))

            val vol = h.state().volume
            Probe.record("volume_before", vol)
            if (vol == null) {
                val a = h.ctl(ControlRequest(ControlRequest.VOLUME, level = 3.0))
                assertTrue("fixed volume: not applied ($a)", a is CastClient.Answer.Ignored)
            } else {
                val target = (vol.max / 2).coerceAtLeast(1)
                assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlRequest.VOLUME, level = target.toDouble())))
                h.waitState("volume $target") { it.volume?.level == target }
                assertEquals(CastClient.Answer.Applied, h.ctl(ControlRequest(ControlRequest.VOLUME, level = 100.0)))
                h.waitState("volume clamped to ${vol.max}") { it.volume?.level == vol.max }
                assertTrue(SendHelpers.logged("volume action=level level=$target"))
                h.ctl(ControlRequest(ControlRequest.VOLUME, level = vol.level.toDouble())) // put it back
            }
        }
    }
}
