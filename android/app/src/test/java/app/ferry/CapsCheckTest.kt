package app.ferry

import app.ferry.cast.CapsCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Ph16 (M7): a video's size against the TV's decoder caps — rotation swap, long/short side, 4K vs 1080p. */
class CapsCheckTest {
    @Test fun fourKOnA1080pTv() {
        assertEquals(false, CapsCheck.fits(3840, 2160, 0, "1920x1080"))
        assertEquals(true, CapsCheck.fits(3840, 2160, 0, "3840x2160"))
        assertEquals(true, CapsCheck.fits(1920, 1080, 0, "1920x1080"))
        assertEquals(true, CapsCheck.fits(1280, 720, 0, "1920x1080"))
    }

    @Test fun portraitComparesLongAndShortSide() {
        assertEquals(true, CapsCheck.fits(1080, 1920, 0, "1920x1080")) // a phone's portrait video, coded upright
        assertEquals(true, CapsCheck.fits(1920, 1080, 90, "1920x1080")) // coded landscape, rotation 90
        assertEquals(false, CapsCheck.fits(2160, 3840, 0, "1920x1080"))
        assertEquals(false, CapsCheck.fits(3840, 2160, 270, "1920x1080"))
        assertEquals(true, CapsCheck.fits(3840, 2160, 270, "3840x2160"))
        assertEquals(false, CapsCheck.fits(1920, 1200, 0, "1920x1080")) // short side too long
        assertEquals(true, CapsCheck.fits(1920, 1080, -90, "1920x1080"))
    }

    @Test fun unknown() {
        assertNull(CapsCheck.fits(1920, 1080, 0, null))
        assertNull(CapsCheck.fits(1920, 1080, 0, "big"))
        assertNull(CapsCheck.fits(0, 0, 0, "1920x1080"))
        assertEquals(2560 to 1440, CapsCheck.parse("2560x1440"))
        assertNull(CapsCheck.parse(""))
    }

    /** Ph18 [PO12]: the preview / Play on TV warning "4K — too large for this TV" by the codec's own maximum. */
    @Test fun previewWarning() {
        val tv = app.ferry.core.model.CapsInfo(avcMax = "1920x1080", hevcMax = "3840x2160")
        assertEquals(true, app.ferry.cast.CapsVerdict.tooLarge(3840, 2160, 0, "video/avc", tv))
        assertEquals(false, app.ferry.cast.CapsVerdict.tooLarge(3840, 2160, 0, "video/hevc", tv))
        assertEquals(false, app.ferry.cast.CapsVerdict.tooLarge(1920, 1080, 90, "video/avc", tv))
        assertEquals("no caps for the codec: no warning", false, app.ferry.cast.CapsVerdict.tooLarge(3840, 2160, 0, "video/x-vnd.on2.vp9", tv))
        assertEquals("unknown TV: no warning", false, app.ferry.cast.CapsVerdict.tooLarge(3840, 2160, 0, "video/avc", null))
    }
}
