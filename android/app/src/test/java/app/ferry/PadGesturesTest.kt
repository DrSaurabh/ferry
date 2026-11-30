package app.ferry

import app.ferry.ui.phone.controller.PadGestures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** M20, M25-C5, R2, R8: the pad's edge band vs centre tap, swipes by the larger axis, pan only when zoomed, pinch steps. */
class PadGesturesTest {
    private val d = 3f // px per dp
    private val w = 1000f
    private val h = 900f
    private val band = PadGestures.bandPx(w, h, d)

    @Test fun bandIs40dpOnAPhoneSizedPad() {
        assertEquals(120f, band, 0.01f)
        assertEquals("a small pad: at most 20 % of its smaller side", 40f, PadGestures.bandPx(300f, 200f, d), 0.01f)
    }

    @Test fun tapInTheBandIsThatArrowElsewhereOk() {
        assertEquals("up", PadGestures.tap(500f, 10f, w, h, band))
        assertEquals("down", PadGestures.tap(500f, 890f, w, h, band))
        assertEquals("left", PadGestures.tap(5f, 450f, w, h, band))
        assertEquals("right", PadGestures.tap(995f, 450f, w, h, band))
        assertEquals("ok", PadGestures.tap(500f, 450f, w, h, band))
        assertEquals("just inside the band", "left", PadGestures.tap(119f, 450f, w, h, band))
        assertEquals("just outside the band: OK (most of the pad)", "ok", PadGestures.tap(130f, 450f, w, h, band))
        assertEquals("a corner goes to the nearer edge", "up", PadGestures.tap(40f, 20f, w, h, band))
    }

    @Test fun swipeAtLeast32dpByTheLargerAxis() {
        val min = PadGestures.SWIPE_DP * d
        assertNull(PadGestures.swipe(90f, 20f, min))
        assertEquals("right", PadGestures.swipe(96f, 20f, min))
        assertEquals("left", PadGestures.swipe(-200f, 150f, min))
        assertEquals("down", PadGestures.swipe(50f, 120f, min))
        assertEquals("up", PadGestures.swipe(-30f, -300f, min))
        assertEquals(300L, PadGestures.REPEAT_MS)
    }

    @Test fun dragPansOnlyWhenZoomed() {
        assertFalse(PadGestures.pans(1.0))
        assertTrue(PadGestures.pans(1.5))
        assertEquals(0.1 to -0.5, PadGestures.pan(100f, -450f, w, h))
        assertEquals("clamped", 1.0 to -1.0, PadGestures.pan(5000f, -5000f, w, h))
    }

    @Test fun pinchSteps() {
        assertEquals("in", PadGestures.pinch(1.3f))
        assertEquals("out", PadGestures.pinch(0.75f))
        assertNull(PadGestures.pinch(1.1f))
        assertNull(PadGestures.pinch(0.9f))
    }
}
