package app.ferry.core.cast

import app.ferry.core.FerryJson
import app.ferry.core.model.BookInfo
import app.ferry.core.model.LoopInfo
import app.ferry.core.model.PlaylistInfo
import app.ferry.core.model.TvStateV2
import app.ferry.core.model.VolumeInfo
import app.ferry.core.model.ZoomInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** State v3 JSON (design §5.3; plan §2.3, Ph29a U `StateV3JsonTest`), incl. both mixed-version directions (CP219). */
class StateV3JsonTest {
    private val full = TvStateV3(
        api = ControlV3.API, screen = TvStateV2.SCREEN_PLAYER, kind = "video", source = TvStateV2.SOURCE_PC,
        title = "holiday.mp4", playing = false, positionMs = 61_000, durationMs = 600_000,
        zoom = ZoomInfo(zoomable = true, level = 2.3, min = 1.0, max = 4.0, kind = ControlV3.ZOOM_KIND_VIEW),
        volume = VolumeInfo(level = 7, max = 15, muted = false),
        dateAvailable = true, foreground = true, overlay = "menu", speed = 1.5,
        loop = LoopInfo(aMs = 10_000, bMs = 20_000), frameMs = 33, path = "C: › Videos",
        book = BookInfo("Kim", 34), playlist = PlaylistInfo(index = 2, count = 5),
    )

    @Test
    fun v3NamesOnTheWire() {
        val text = FerryJson.encodeToString(TvStateV3.serializer(), full)
        for (part in listOf(
            "\"api\":3", "\"foreground\":true", "\"overlay\":\"menu\"", "\"speed\":1.5",
            "\"loop\":{\"a_ms\":10000,\"b_ms\":20000}", "\"frame_ms\":33", "\"path\":\"C: › Videos\"",
            "\"book\":{\"title\":\"Kim\",\"percent\":34}", "\"playlist\":{\"index\":2,\"count\":5}",
            "\"min\":1.0", "\"max\":4.0", "\"kind\":\"view\"", "\"date_available\":true",
        )) assertTrue("$part in $text", text.contains(part))
        assertEquals(full, FerryJson.decodeFromString(TvStateV3.serializer(), text))
    }

    @Test
    fun unfilledV3FieldsAreLeftOut() {
        // What the TV sends until it fills the v3 fields: exactly the 2.2 (v2) JSON, no new names.
        val text = FerryJson.encodeToString(TvStateV3.serializer(), TvStateV2(api = TvStateV2.API, screen = "home"))
        for (name in listOf("foreground", "overlay", "speed", "loop", "frame_ms", "path", "book", "playlist", "min", "max"))
            assertFalse("$name in $text", text.contains("\"$name\""))
        assertFalse(text, text.contains("\"kind\":\"view\""))
    }

    /** A 2.2 phone reads a 2.1 TV (frozen [LegacyTvStateV2]): v3 fields null → phone falls back to 2.1 controls. */
    @Test
    fun newPhoneReadsOldTv() {
        val old = LegacyTvStateV2(api = 2, screen = "viewer", kind = "photos", zoom = LegacyTvStateV2.Zoom(true, 2.0),
            volume = LegacyTvStateV2.Volume(5, 15, false))
        val s = FerryJson.decodeFromString(TvStateV3.serializer(), FerryJson.encodeToString(LegacyTvStateV2.serializer(), old))
        assertEquals(2, s.api)
        assertEquals(2.0, s.zoom.level, 0.0)
        assertTrue(s.zoom.zoomable)
        assertNull(s.zoom.min)
        assertNull(s.zoom.kind)
        assertEquals(VolumeInfo(5, 15, false), s.volume)
        assertNull(s.foreground)
        assertNull(s.speed)
        assertNull(s.loop)
        assertNull(s.frameMs)
        assertNull(s.playlist)
        // A 2.0 TV: no api at all = 1 (M16).
        assertEquals(1, FerryJson.decodeFromString(TvStateV3.serializer(), """{"kind":"video","playing":true}""").api)
    }

    /** A 2.1 phone reads a 2.2 TV: its frozen v2 parser ignores the v3 names and keeps every 2.1 field. */
    @Test
    fun oldPhoneReadsNewTv() {
        val old = FerryJson.decodeFromString(LegacyTvStateV2.serializer(), FerryJson.encodeToString(TvStateV3.serializer(), full))
        assertEquals(3, old.api)
        assertEquals("player", old.screen)
        assertEquals(61_000L, old.positionMs)
        assertEquals(LegacyTvStateV2.Zoom(true, 2.3), old.zoom)
        assertEquals(LegacyTvStateV2.Volume(7, 15, false), old.volume)
    }
}
