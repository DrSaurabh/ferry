package app.ferry

import app.ferry.core.upload.Gps
import app.ferry.media.ItemMetaRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** What the phone sends about a photo/video (Ph14, PO11, PS5, plan §2.7). */
class ItemMetaTest {
    private val utc = TimeZone.getTimeZone("UTC")

    @Test fun pickedPhotoUsesExifOriginal() {
        assertEquals("2025-01-01 12:00:00", ItemMetaRules.taken("2025:01:01 12:00:00", "2025:02:02 00:00:00", 1L, utc))
    }

    @Test fun sharedStreamWithOnlyDateTime() { // PS5
        assertEquals("2025-02-02 08:30:00", ItemMetaRules.taken(null, "2025:02:02 08:30:00", null, utc))
    }

    @Test fun pickedVideoUsesMediaStoreDateTaken() {
        assertEquals("2025-01-01 12:00:00", ItemMetaRules.taken(null, null, 1_735_732_800_000L, utc))
        assertNull(ItemMetaRules.taken(null, null, null, utc))
        assertNull(ItemMetaRules.taken(null, null, 0L, utc))
    }

    @Test fun photoGps() {
        assertEquals(Gps.Yes, ItemMetaRules.photoGps(true, false))
        assertEquals(Gps.No, ItemMetaRules.photoGps(false, false))
        assertEquals(Gps.Unknown, ItemMetaRules.photoGps(null, false))
        assertEquals(Gps.Removed, ItemMetaRules.photoGps(true, true))
    }

    @Test fun videoGpsViaRetrieverLocation() {
        assertEquals(Gps.Yes, ItemMetaRules.videoGps("+51.5074-000.1278/", original = true, withoutLocation = false))
        assertEquals(Gps.No, ItemMetaRules.videoGps(null, original = true, withoutLocation = false))
        assertEquals("redacted stream: can't tell", Gps.Unknown, ItemMetaRules.videoGps(null, original = false, withoutLocation = false))
        assertEquals(Gps.Removed, ItemMetaRules.videoGps(null, original = false, withoutLocation = true))
    }

    @Test fun batchValues() {
        assertEquals("3f2a;1;5", ItemMetaRules.batch("3f2a", 0, 5))
        val id = ItemMetaRules.newBatchId(java.util.Random(1))
        assertTrue(id, Regex("^[0-9a-f]{4}$").matches(id))
    }
}
