package app.ferry.core.model

import app.ferry.core.FerryJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ph16: TV state v2 JSON (design §1.3, plan §2.5, M13, M16). */
class StateV2JsonTest {
    private val full = """{ "api":2, "app":"2.1.57", "device":"Saurabh's FireTVStick",
      "screen":"player", "kind":"video", "source":"pc",
      "title":"big.mp4", "index":0, "count":1, "playing":true, "position_ms":61000, "duration_ms":300000,
      "interval_ms":5000, "shuffle":false, "date_line":true,
      "zoom":{"zoomable":true,"level":1.0}, "volume":{"level":7,"max":15,"muted":false},
      "text_field":{"label":"PC address","value":"192.168.1."},
      "caps":{"avc_max":"1920x1080","hevc_max":"1920x1080","hevc10":false,"vp9_max":null},
      "page":{"n":3,"of":12}, "time_ms":1764000000000 }"""

    @Test fun designExampleDecodes() {
        val s = FerryJson.decodeFromString(TvStateV2.serializer(), full)
        assertEquals(2, s.api)
        assertEquals("player", s.screen)
        assertEquals("pc", s.source)
        assertEquals(61_000L, s.positionMs)
        assertTrue(s.dateLine)
        assertEquals(VolumeInfo(7, 15, false), s.volume)
        assertEquals(TextFieldInfo("PC address", "192.168.1."), s.textField)
        assertEquals("1920x1080", s.caps.avcMax)
        assertNull(s.caps.vp9Max)
        assertEquals(PageInfo(3, 12), s.page)
        assertEquals(1_764_000_000_000L, s.timeMs)
    }

    @Test fun twoPointOhStateIsApiOne() { // M16: missing api = 1
        val old = """{"kind":"video","index":2,"count":5,"title":"VID_3.mp4","playing":true,"position_ms":61000,"duration_ms":300000,"interval_ms":0}"""
        val s = FerryJson.decodeFromString(TvStateV2.serializer(), old)
        assertEquals(1, s.api)
        assertEquals("video", s.kind)
        assertEquals(61_000L, s.positionMs)
        assertNull(s.volume)
        assertNull(s.textField)
        assertFalse(s.zoom.zoomable)
        assertEquals(1, FerryJson.decodeFromString(TvStateV2.serializer(), "{}").api)
    }

    @Test fun twoPointOhPhoneReadsV2State() { // a 2.0 phone decodes CastState from a 2.1 TV's answer
        val c = FerryJson.decodeFromString(CastState.serializer(), full)
        assertEquals(CastState("video", 0, 1, "big.mp4", true, 61_000, 300_000, 5_000), c)
        val s = FerryJson.decodeFromString(TvStateV2.serializer(), full)
        assertEquals(c, s.toCastState())
    }

    @Test fun fixedVolumeAndNoTextFieldAreLeftOut() { // M13: volume null = fixed; nulls are omitted (B163)
        val s = TvStateV2(api = TvStateV2.API, screen = TvStateV2.SCREEN_HOME, volume = null)
        val o = FerryJson.parseToJsonElement(FerryJson.encodeToString(TvStateV2.serializer(), s)).jsonObject
        assertFalse(o.containsKey("volume"))
        assertFalse(o.containsKey("text_field"))
        assertEquals("2", o["api"]!!.jsonPrimitive.content)
        assertEquals("home", o["screen"]!!.jsonPrimitive.content)
        assertEquals("idle", o["kind"]!!.jsonPrimitive.content)
        assertEquals("none", o["source"]!!.jsonPrimitive.content)
        assertNull(FerryJson.decodeFromString(TvStateV2.serializer(), o.toString()).volume)
    }

    @Test fun roundTrip() {
        val s = FerryJson.decodeFromString(TvStateV2.serializer(), full)
        assertEquals(s, FerryJson.decodeFromString(TvStateV2.serializer(), FerryJson.encodeToString(TvStateV2.serializer(), s)))
    }

    @Test fun fromCastKeepsThe20Fields() {
        val c = CastState("photos", 1, 3, "b.jpg", true, 0, 0, 3_000)
        val s = TvStateV2.fromCast(c, TvStateV2.SCREEN_CAST_PHOTOS)
        assertEquals(c, s.toCastState())
        assertEquals("phone", s.source)
        assertEquals("cast_photos", s.screen)
    }
}
