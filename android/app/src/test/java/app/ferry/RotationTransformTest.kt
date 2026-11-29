package app.ferry

import app.ferry.player.RotationTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Ph17a (M2): the fallback TextureView matrix for 0/90/180/270 and the box swap. */
class RotationTransformTest {
    private val eps = 0.01f

    private fun assertPoint(exp: Pair<Float, Float>, got: Pair<Float, Float>) {
        assertEquals(exp.first, got.first, eps)
        assertEquals(exp.second, got.second, eps)
    }

    @Test fun constantIsOffByDefault() {
        assertFalse(RotationTransform.MANUAL_ROTATION)
    }

    @Test fun boxSwapsFor90And270() {
        // A 640x360 video tagged 90 is portrait: in a 1920x1080 view it is 607.5 wide and 1080 high.
        val (w, h) = RotationTransform.box(1920f, 1080f, 640f, 360f, 90)
        assertEquals(607.5f, w, eps)
        assertEquals(1080f, h, eps)
        val (w2, h2) = RotationTransform.box(1920f, 1080f, 640f, 360f, 270)
        assertEquals(607.5f, w2, eps)
        assertEquals(1080f, h2, eps)
        val (w3, h3) = RotationTransform.box(1920f, 1080f, 640f, 360f, 180)
        assertEquals(1920f, w3, eps)
        assertEquals(1080f, h3, eps)
        assertEquals(270, RotationTransform.normal(-90))
    }

    @Test fun noRotationIsIdentityForAFittingVideo() {
        val r = RotationTransform.compute(1920f, 1080f, 1280f, 720f, 0)
        val id = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        for (i in id.indices) assertEquals("value $i", id[i], r.values[i], eps)
    }

    @Test fun ninetyMapsTheFrameIntoAnUprightCentredBox() {
        val r = RotationTransform.compute(1920f, 1080f, 640f, 360f, 90)
        // The texture's corners (it covers the view) land on the corners of the centred 607.5 x 1080 box.
        val left = (1920f - 607.5f) / 2f
        val right = left + 607.5f
        assertPoint(right to 0f, RotationTransform.map(r.values, 0f, 0f)) // top-left of the frame → top-right (clockwise)
        assertPoint(left to 1080f, RotationTransform.map(r.values, 1920f, 1080f))
        assertPoint(960f to 540f, RotationTransform.map(r.values, 960f, 540f)) // centre stays
        assertEquals(607.5f, r.boxW, eps)
        assertEquals(1080f, r.boxH, eps)
    }

    @Test fun oneEightyFlips() {
        val r = RotationTransform.compute(1920f, 1080f, 1920f, 1080f, 180)
        assertPoint(1920f to 1080f, RotationTransform.map(r.values, 0f, 0f))
        assertPoint(0f to 0f, RotationTransform.map(r.values, 1920f, 1080f))
    }

    @Test fun twoSeventyIsCounterClockwise() {
        val r = RotationTransform.compute(1920f, 1080f, 640f, 360f, 270)
        val left = (1920f - 607.5f) / 2f
        assertPoint(left to 1080f, RotationTransform.map(r.values, 0f, 0f)) // top-left → bottom-left
        assertPoint(960f to 540f, RotationTransform.map(r.values, 960f, 540f))
    }
}
