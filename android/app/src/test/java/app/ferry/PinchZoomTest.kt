package app.ferry

import app.ferry.ui.phone.controller.SliderMath
import org.junit.Assert.assertEquals
import org.junit.Test

/** R21 [PS220a] (Ph29b): a pinch on the pad sends absolute levels, continuous, from the level it started at. */
class PinchZoomTest {
    private val view = SliderMath.zoomRange(null, null, null)

    @Test fun pinchScalesTheStartLevel() {
        assertEquals(2.0, SliderMath.pinchLevel(1.0, 2f, view), 0.0)
        assertEquals(1.5, SliderMath.pinchLevel(2.0, 0.75f, view), 0.0)
        assertEquals(2.3, SliderMath.pinchLevel(2.0, 1.15f, view), 0.0)
    }

    @Test fun pinchIsClampedToTheRange() {
        assertEquals(4.0, SliderMath.pinchLevel(3.0, 5f, view), 0.0)
        assertEquals(1.0, SliderMath.pinchLevel(1.5, 0.2f, view), 0.0)
        assertEquals(1.5, SliderMath.pinchLevel(1.5, 0f, view), 0.0) // no distance yet: unchanged
    }

    @Test fun pinchIsContinuous() {
        // small finger moves give small level changes (no 1.25 steps as in 2.1)
        val a = SliderMath.pinchLevel(1.0, 1.05f, view)
        val b = SliderMath.pinchLevel(1.0, 1.10f, view)
        assertEquals(1.05, a, 0.0)
        assertEquals(1.10, b, 0.0)
    }
}
