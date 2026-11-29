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
}
