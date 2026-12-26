package app.ferry

import app.ferry.ui.phone.controller.SliderMath
import org.junit.Assert.assertEquals
import org.junit.Test

/** R21 / M229 (Ph29b): slider ↔ value mapping, volume snapping, one step per tap or −/+. */
class SliderMathTest {
    private val view = SliderMath.zoomRange(null, null, null)

    @Test fun olderTvRangeIsOneToFour() {
        assertEquals(1.0, view.start, 0.0)
        assertEquals(4.0, view.endInclusive, 0.0)
        val text = SliderMath.zoomRange(null, null, "text")
        assertEquals(0.8, text.start, 0.0)
        assertEquals(2.0, text.endInclusive, 0.0)
        val tv = SliderMath.zoomRange(1.0, 3.0, "view")
        assertEquals(3.0, tv.endInclusive, 0.0)
    }

    @Test fun zoomFractionRoundTrips() {
        for (z in listOf(1.0, 1.5, 2.3, 3.75, 4.0)) assertEquals(z, SliderMath.zoomAt(SliderMath.fraction(z, view), view), 0.011)
        assertEquals(0f, SliderMath.fraction(0.5, view), 0f) // clamped
        assertEquals(1f, SliderMath.fraction(9.0, view), 0f)
        assertEquals(2.5, SliderMath.zoomAt(0.5f, view), 0.0)
    }

    @Test fun volumeSnapsToTheSticksSteps() {
        assertEquals(7, SliderMath.volumeAt(7.4f / 15, 15))
        assertEquals(8, SliderMath.volumeAt(7.6f / 15, 15))
        assertEquals(0, SliderMath.volumeAt(-0.2f, 15))
        assertEquals(15, SliderMath.volumeAt(1.3f, 15))
        for (f in 0..100) {
            val v = SliderMath.volumeAt(f / 100f, 15)
            assertEquals(v.toDouble(), v.toDouble(), 0.0)
            assert(v in 0..15)
        }
    }

    @Test fun nudgesAreOneStep() {
        assertEquals(1.25, SliderMath.zoomNudge(1.0, 1, view), 0.0)
        assertEquals(1.0, SliderMath.zoomNudge(1.25, -1, view), 0.0)
        assertEquals(4.0, SliderMath.zoomNudge(3.9, 1, view), 0.0)
        assertEquals(1.0, SliderMath.zoomNudge(1.1, -1, view), 0.0)
        assertEquals(8, SliderMath.volumeNudge(7, 1, 15))
        assertEquals(15, SliderMath.volumeNudge(15, 1, 15))
        assertEquals(0, SliderMath.volumeNudge(0, -1, 15))
    }

    @Test fun textSizesAreTheReadersSteps() { // 2.3 Ph56 (D§8.6)
        val text = SliderMath.zoomRange(null, null, "text")
        assertEquals(1.2, SliderMath.zoomNudge(1.0, 1, text, text = true), 0.0)
        assertEquals(1.4, SliderMath.zoomNudge(1.2, 1, text, text = true), 0.0)
        assertEquals(0.8, SliderMath.zoomNudge(1.0, -1, text, text = true), 0.0)
        assertEquals(2.0, SliderMath.zoomNudge(2.0, 1, text, text = true), 0.0)
        assertEquals(0.8, SliderMath.zoomAt(0f, text, text = true), 0.0)
        assertEquals(1.4, SliderMath.zoomAt(0.5f, text, text = true), 0.0)
        assertEquals(1.2, SliderMath.zoomAt(0.36f, text, text = true), 0.0)
    }

    @Test fun tapOnTheTrackIsOneStepTowardTheTap() { // M229
        assertEquals(1, SliderMath.tapDir(0.2f, 0.9f, 0.05f))
        assertEquals(-1, SliderMath.tapDir(0.8f, 0.1f, 0.05f))
        assertEquals(0, SliderMath.tapDir(0.5f, 0.53f, 0.05f)) // on the thumb: nothing
        // a far tap still moves only one volume step / one zoom step
        val dir = SliderMath.tapDir(SliderMath.fraction(1.0, view), 1f, 0.05f)
        assertEquals(1.25, SliderMath.zoomNudge(1.0, dir, view), 0.0)
        assertEquals(4, SliderMath.volumeNudge(3, SliderMath.tapDir(3f / 15, 1f, 0.05f), 15))
    }

    @Test fun labels() {
        assertEquals("2.3", SliderMath.zoomText(2.3))
        assertEquals("130", SliderMath.percentText(1.3))
    }
}
