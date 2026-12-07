package app.ferry

import app.ferry.core.upload.Gps
import app.ferry.media.ItemMetaRules
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.2 (B11, M217(3)): "removed" is read from the raw EXIF attribute strings, not from `getLatLong()` (which reports
 * zeroed tags as 0°, 0° = "GPS yes" — the 2.1 behaviour this replaces).
 */
class GpsRawRemovedTest {
    private val zero = "0/1,0/1,0/1"

    @Test fun realLocationIsYes() {
        assertEquals(Gps.Yes, ItemMetaRules.gpsRaw("51/1,30/1,1234/100", "N", "0/1,7/1,40/1", "W"))
        assertEquals("one axis zero is a real place", Gps.Yes, ItemMetaRules.gpsRaw(zero, "N", "77/1,12/1,0/1", "E"))
    }

    @Test fun zeroedTagsAreRemoved() {
        assertEquals(Gps.Removed, ItemMetaRules.gpsRaw(zero, "N", zero, "E"))
        assertEquals(Gps.Removed, ItemMetaRules.gpsRaw("0/1,0/1,0/100", null, "0/10000,0/1,0/1", null))
        assertEquals(Gps.Removed, ItemMetaRules.gpsRaw(" 0/1, 0/1, 0/1 ", "N", "0/1,0/1,0/1", "E"))
    }

    @Test fun zeroOverZeroIsRemoved() {
        assertEquals(Gps.Removed, ItemMetaRules.gpsRaw("0/0,0/0,0/0", "N", "0/0,0/0,0/0", "E"))
        assertEquals(Gps.Removed, ItemMetaRules.gpsRaw("51/1,0/0,0/1", "N", "0/1,7/1,40/1", "W"))
    }

    @Test fun refWithoutValuesIsRemoved() {
        assertEquals(Gps.Removed, ItemMetaRules.gpsRaw(null, "N", null, "E"))
        assertEquals(Gps.Removed, ItemMetaRules.gpsRaw("", "N", "", null))
        assertEquals("only one of the two", Gps.Removed, ItemMetaRules.gpsRaw("51/1,30/1,0/1", "N", null, null))
    }

    @Test fun noTagsIsNo() {
        assertEquals(Gps.No, ItemMetaRules.gpsRaw(null, null, null, null))
        assertEquals(Gps.No, ItemMetaRules.gpsRaw("", " ", null, ""))
    }

    @Test fun garbageIsUnknown() {
        assertEquals(Gps.Unknown, ItemMetaRules.gpsRaw("north", "N", zero, "E"))
        assertEquals(Gps.Unknown, ItemMetaRules.gpsRaw("51/x,1/1,0/1", "N", "1/1,1/1,1/1", "E"))
    }

    @Test fun photoGpsRawKeepsTheChoice() {
        assertEquals(Gps.Removed, ItemMetaRules.photoGpsRaw(Gps.Yes, withoutLocation = true))
        assertEquals(Gps.Removed, ItemMetaRules.photoGpsRaw(Gps.Removed, false))
        assertEquals(Gps.Unknown, ItemMetaRules.photoGpsRaw(null, false))
        assertEquals(Gps.Yes, ItemMetaRules.photoGpsRaw(Gps.Yes, false))
    }
}
