package app.ferry

import app.ferry.ui.common.ZoomMath
import app.ferry.ui.phone.PreviewLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Zoom/pan arithmetic (P12, T7) and the preview's top line (M24); Ph14. */
class ZoomMathTest {
    @Test fun steps() {
        assertEquals(1.5f, ZoomMath.stepUp(1f))
        assertEquals(2f, ZoomMath.stepUp(1.5f))
        assertEquals(4f, ZoomMath.stepUp(4f))
        assertEquals(3f, ZoomMath.stepDown(4f))
        assertEquals(1f, ZoomMath.stepDown(1f))
        assertEquals(1f, ZoomMath.clampScale(0.3f))
        assertEquals(4f, ZoomMath.clampScale(9f))
    }

    @Test fun fitKeepsAspect() {
        assertEquals(1000f to 750f, ZoomMath.fitSize(1000f, 2000f, 4000f, 3000f)) // landscape photo on a portrait phone
        assertEquals(500f to 1000f, ZoomMath.fitSize(1000f, 1000f, 1000f, 2000f))
    }

    @Test fun offsetsClampedToTheOverhang() {
        // fit 1000×750 in 1000×2000: at 1× nothing overhangs; at 2× 2000×1500 → x ±500, y 0 (still inside 2000)
        assertEquals(0f to 0f, ZoomMath.maxOffset(1f, 1000f, 2000f, 4000f, 3000f))
        assertEquals(500f to 0f, ZoomMath.maxOffset(2f, 1000f, 2000f, 4000f, 3000f))
        assertEquals(1500f to 500f, ZoomMath.maxOffset(4f, 1000f, 2000f, 4000f, 3000f))
        assertEquals(500f, ZoomMath.clamp(900f, 500f))
        assertEquals(-500f, ZoomMath.clamp(-900f, 500f))
    }

    @Test fun previewLine() { // M24: "4K · 0:42", no codec names
        assertEquals("4K · 0:42", PreviewLine.of(3840, 2160, 42_000, true))
        assertEquals("4K · 0:42", PreviewLine.of(2160, 3840, 41_600, true)) // portrait
        assertEquals("1080p · 1:02:03", PreviewLine.of(1920, 1080, 3_723_000, true))
        assertEquals("360p · 0:03", PreviewLine.of(640, 360, 3_000, true))
        assertEquals("0:05", PreviewLine.of(0, 0, 5_000, true))
        assertEquals("4000 × 3000", PreviewLine.of(4000, 3000, 0, false))
        assertNull(PreviewLine.resolution(0, 10))
    }
}
