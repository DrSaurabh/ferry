package app.ferry

import app.ferry.core.FerryJson
import app.ferry.core.model.CastItem
import app.ferry.core.model.TvStateV2
import app.ferry.ui.tv.DateLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ph28b (CO10, B21): cast items carry `taken_ms`; the TV's date line uses it; `date_available` says if any has one. */
class DateLineTest {
    @Test
    fun castItemCarriesTakenMsAndOlderBodiesStillDecode() {
        val withDate = CastItem("http://p/c/t/0/a.jpg", "a.jpg", "image/jpeg", 10, takenMs = 1_700_000_000_000)
        val json = FerryJson.encodeToString(CastItem.serializer(), withDate)
        assertTrue(json, json.contains("\"taken_ms\":1700000000000"))
        assertEquals(withDate, FerryJson.decodeFromString(CastItem.serializer(), json))
        val noDate = FerryJson.encodeToString(CastItem.serializer(), withDate.copy(takenMs = null))
        assertFalse("left out when unknown: $noDate", noDate.contains("taken_ms"))
        val old = FerryJson.decodeFromString(CastItem.serializer(), """{"url":"u","name":"n","mime":"image/jpeg"}""")
        assertNull(old.takenMs)
    }

    @Test
    fun photosFromCastItems() {
        val a = DateLine.photoOf(CastItem("u1", "a.jpg", "image/jpeg", takenMs = 1_700_000_000_000))
        val b = DateLine.photoOf(CastItem("u2", "b.jpg", "image/jpeg"))
        val z = DateLine.photoOf(CastItem("u3", "c.jpg", "image/jpeg", takenMs = 0))
        assertEquals(1_700_000_000_000, a.dateMs)
        assertEquals("u1", a.key)
        assertNull(b.dateMs)
        assertNull(z.dateMs)
        assertTrue(DateLine.available(listOf(b, a)))
        assertFalse(DateLine.available(listOf(b, z)))
        assertFalse(DateLine.available(emptyList()))
    }

    @Test
    fun stateDateAvailableOnlyWhenKnown() {
        val off = FerryJson.encodeToString(TvStateV2.serializer(), TvStateV2(dateAvailable = false))
        assertTrue(off, off.contains("\"date_available\":false"))
        val older = FerryJson.encodeToString(TvStateV2.serializer(), TvStateV2())
        assertFalse("an older TV's state has no date_available", older.contains("date_available"))
        assertNull(FerryJson.decodeFromString(TvStateV2.serializer(), "{}").dateAvailable)
    }
}
