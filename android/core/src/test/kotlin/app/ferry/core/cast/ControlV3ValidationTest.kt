package app.ferry.core.cast

import app.ferry.core.FerryJson
import app.ferry.core.HostPort
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ControlResult
import app.ferry.core.model.ControlValidation
import app.ferry.core.model.TvStateV2
import app.ferry.core.net.FerryHttp
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** TV control API v3 field rules (design §5.3, §5.2.4; plan Ph29a U `ControlV3ValidationTest`). */
class ControlV3ValidationTest {
    private fun ok(c: ControlRequest) = assertNull("$c", ControlV3.problem(c))
    private fun bad(c: ControlRequest) = assertNotNull("$c", ControlV3.problem(c))
    private fun req(json: String) = FerryJson.decodeFromString(ControlRequest.serializer(), json)

    @Test
    fun zoomLevelIsAbsoluteAndBounded() {
        ok(ControlRequest(ControlRequest.ZOOM, id = 1, level = 1.0))
        ok(ControlRequest(ControlRequest.ZOOM, id = 1, level = 2.3))
        ok(ControlRequest(ControlRequest.ZOOM, id = 1, level = 4.0))
        ok(ControlRequest(ControlRequest.ZOOM, id = 1, level = 0.8)) // books: text size 80 %
        ok(ControlRequest(ControlRequest.ZOOM, id = 1, level = 2.0, panDx = 0.5, panDy = -1.0))
        bad(ControlRequest(ControlRequest.ZOOM, id = 1, level = 0.79))
        bad(ControlRequest(ControlRequest.ZOOM, id = 1, level = 4.01))
        bad(ControlRequest(ControlRequest.ZOOM, id = 1, level = Double.NaN))
        bad(ControlRequest(ControlRequest.ZOOM, id = 1, level = 2.0, zoom = "in"))
        bad(ControlRequest(ControlRequest.ZOOM, id = 1, level = 2.0, panDx = 1.5))
    }

    @Test
    fun volumeLevelIsAWholeStep() {
        ok(ControlRequest(ControlRequest.VOLUME, id = 1, level = 0.0))
        ok(ControlRequest(ControlRequest.VOLUME, id = 1, level = 7.0))
        ok(ControlRequest(ControlRequest.VOLUME, id = 1, level = 15.0))
        bad(ControlRequest(ControlRequest.VOLUME, id = 1, level = 7.5))
        bad(ControlRequest(ControlRequest.VOLUME, id = 1, level = -1.0))
        bad(ControlRequest(ControlRequest.VOLUME, id = 1, level = 101.0))
        bad(ControlRequest(ControlRequest.VOLUME, id = 1, level = 3.0, volume = "up"))
        ok(req("""{"action":"volume","id":4,"level":7}"""))
    }

    @Test
    fun scrubNeedsPhaseAndPosition() {
        for (p in ControlV3.PHASES) ok(ControlRequest(ControlV3.SCRUB, id = 1, phase = p, positionMs = 12_000))
        ok(ControlRequest(ControlV3.SCRUB, id = 1, phase = "move", positionMs = 0))
        bad(ControlRequest(ControlV3.SCRUB, id = 1, phase = "drag", positionMs = 1))
        bad(ControlRequest(ControlV3.SCRUB, id = 1, phase = "end"))
        bad(ControlRequest(ControlV3.SCRUB, id = 1, positionMs = 1))
        bad(ControlRequest(ControlV3.SCRUB, id = 1, phase = "end", positionMs = -1))
    }

    @Test
    fun frameDirIsOneStep() {
        ok(ControlRequest(ControlV3.FRAME, id = 1, dir = 1))
        ok(ControlRequest(ControlV3.FRAME, id = 1, dir = -1))
        bad(ControlRequest(ControlV3.FRAME, id = 1, dir = 0))
        bad(ControlRequest(ControlV3.FRAME, id = 1, dir = 2))
        bad(ControlRequest(ControlV3.FRAME, id = 1))
    }

    @Test
    fun speedOnlyTheSheetValues() {
        for (v in listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0)) ok(ControlRequest(ControlV3.SPEED, id = 1, value = v))
        ok(req("""{"action":"speed","id":2,"value":1}"""))
        for (v in listOf(0.25, 1.1, 3.0, 0.0, -1.0, Double.NaN)) bad(ControlRequest(ControlV3.SPEED, id = 1, value = v))
        bad(ControlRequest(ControlV3.SPEED, id = 1))
    }

    @Test
    fun loopOpOrMarks() {
        for (op in ControlV3.LOOP_OPS) ok(ControlRequest(ControlV3.LOOP, id = 1, op = op))
        ok(req("""{"action":"loop","id":3,"a_ms":1000,"b_ms":5000}"""))
        // Too short is the TV's decision (409 ignored:loop_too_short), not a malformed request.
        ok(ControlRequest(ControlV3.LOOP, id = 1, aMs = 5_000, bMs = 5_500))
        bad(ControlRequest(ControlV3.LOOP, id = 1, op = "toggle"))
        bad(ControlRequest(ControlV3.LOOP, id = 1, op = "clear", aMs = 1, bMs = 2_000))
        bad(ControlRequest(ControlV3.LOOP, id = 1, aMs = 1_000))
        bad(ControlRequest(ControlV3.LOOP, id = 1, aMs = -1, bMs = 2_000))
        bad(ControlRequest(ControlV3.LOOP, id = 1))
        assertTrue(ControlV3.loopLongEnough(1_000, 2_000))
        assertFalse(ControlV3.loopLongEnough(1_000, 1_999))
        assertFalse(ControlV3.loopLongEnough(5_000, 1_000))
    }

    @Test
    fun frontNeedsNothingAndUnknownStaysUnknown() {
        ok(ControlRequest(ControlV3.FRONT, id = 1))
        bad(ControlRequest("rotate", id = 1))
    }

    /** Ph32 (M2, B388): `install` carries exactly one http `.apk` item. */
    @Test
    fun installNeedsOneHttpApk() {
        val apk = app.ferry.core.model.CastItem("http://10.0.0.2:8767/c/t/0/Ferry.apk", "Ferry.apk", "application/vnd.android.package-archive", 9)
        ok(ControlRequest(ControlV3.INSTALL, id = 1, items = listOf(apk)))
        bad(ControlRequest(ControlV3.INSTALL, id = 1))
        bad(ControlRequest(ControlV3.INSTALL, id = 1, items = listOf(apk, apk)))
        bad(ControlRequest(ControlV3.INSTALL, id = 1, items = listOf(apk.copy(url = "https://x/Ferry.apk"))))
        bad(ControlRequest(ControlV3.INSTALL, id = 1, items = listOf(apk.copy(name = "Ferry.pdf"))))
    }

    @Test
    fun v3FormIsRecognised() {
        assertTrue(ControlV3.isV3(ControlRequest(ControlRequest.ZOOM, level = 2.0)))
        assertTrue(ControlV3.isV3(ControlRequest(ControlRequest.VOLUME, level = 3.0)))
        for (a in ControlV3.NEW_ACTIONS) assertTrue(a, ControlV3.isV3(ControlRequest(a)))
        // 2.1 forms stay with the 2.1 rules (ControlValidation) and keep working.
        assertFalse(ControlV3.isV3(ControlRequest(ControlRequest.ZOOM, zoom = "in")))
        assertFalse(ControlV3.isV3(ControlRequest(ControlRequest.VOLUME, volume = "up")))
        assertNull(ControlValidation.problem(ControlRequest(ControlRequest.ZOOM, id = 1, zoom = "fit")))
        assertNull(ControlValidation.problem(ControlRequest(ControlRequest.VOLUME, id = 1, volume = "mute")))
    }

    @Test
    fun v3BodiesRoundTrip() {
        val c = ControlRequest(ControlV3.LOOP, id = 9, aMs = 1_000, bMs = 4_000)
        val text = FerryJson.encodeToString(ControlRequest.serializer(), c)
        assertTrue(text, text.contains("\"a_ms\":1000") && text.contains("\"b_ms\":4000"))
        assertEquals(c, req(text))
        // A 2.1 body has none of the v3 fields.
        val old = req("""{"action":"zoom","id":1,"zoom":"in"}""")
        assertNull(old.level)
        assertNull(old.op)
    }

    /** Mixed versions (CP219, §0.3): a 2.1 TV ([LegacyCastReceiverV2]) answers 400 to every v3 body → `OldTv`. */
    @Test
    fun oldTvRefusesEveryV3Body(): Unit = runBlocking {
        val seen = Collections.synchronizedList(mutableListOf<LegacyControlRequestV2>())
        val tv = LegacyCastReceiverV2(object : LegacyCastReceiverV2.Sink {
            override fun onCast(req: CastRequest, fromIp: String) = true
            override fun onControl(c: LegacyControlRequestV2) = LegacyControlResultV2.APPLIED.also { seen += c }
            override fun state() = LegacyTvStateV2(api = 2, screen = "player", kind = "video")
        })
        val port = tv.start()
        try {
            val client = CastClient(FerryHttp.newClient(null, "test"), HostPort("127.0.0.1", port))
            val v3 = listOf(
                ControlRequest(ControlRequest.ZOOM, id = 1, level = 2.0),
                ControlRequest(ControlRequest.VOLUME, id = 2, level = 7.0),
                ControlRequest(ControlV3.SCRUB, id = 3, phase = "move", positionMs = 1_000),
                ControlRequest(ControlV3.FRAME, id = 4, dir = 1),
                ControlRequest(ControlV3.SPEED, id = 5, value = 1.5),
                ControlRequest(ControlV3.LOOP, id = 6, op = "set_a"),
                ControlRequest(ControlV3.FRONT, id = 7),
            )
            for (c in v3) assertEquals("$c", CastClient.Answer.OldTv, client.controlV2(c))
            assertTrue("no v3 body reached the 2.1 sink", seen.isEmpty())
            // 2.1 forms still apply; a 2.2 phone's state reader sees api 2 → no v3 controls.
            assertEquals(CastClient.Answer.Applied, client.controlV2(ControlRequest(ControlRequest.ZOOM, id = 8, zoom = "in")))
            assertEquals(2, client.stateV2().api)
        } finally {
            tv.close()
        }
    }

    /** The 2.2 TV server checks v3 bodies with [ControlV3] (400 + reason) and passes valid ones to the sink. */
    @Test
    fun newTvChecksV3Bodies() {
        val seen = Collections.synchronizedList(mutableListOf<ControlRequest>())
        val tv = CastReceiverServer(object : CastSink {
            override fun onCast(req: CastRequest, fromIp: String) = true
            override fun onControl(c: ControlRequest): ControlResult = ControlResult.APPLIED.also { seen += c }
            override fun state() = TvStateV2(api = TvStateV2.API)
        }, 0)
        val port = tv.start()
        val http = FerryHttp.newClient(null, "test")
        fun post(body: String): Int = http.newCall(
            Request.Builder().url("http://127.0.0.1:$port/api/v1/control")
                .post(body.toRequestBody("application/json; charset=utf-8".toMediaType())).build(),
        ).execute().use { it.code }
        try {
            for (body in listOf(
                """{"action":"zoom","id":1,"level":2.5}""", """{"action":"volume","id":2,"level":7}""",
                """{"action":"scrub","id":3,"phase":"end","position_ms":5000}""", """{"action":"frame","id":4,"dir":-1}""",
                """{"action":"speed","id":5,"value":0.75}""", """{"action":"loop","id":6,"a_ms":0,"b_ms":3000}""",
            )) assertEquals(body, 200, post(body))
            for (body in listOf(
                """{"action":"zoom","id":7,"level":9}""", """{"action":"volume","id":8,"level":2.5}""",
                """{"action":"scrub","id":9,"phase":"end"}""", """{"action":"frame","id":10,"dir":3}""",
                """{"action":"speed","id":11,"value":3}""", """{"action":"loop","id":12,"op":"flip"}""",
            )) assertEquals(body, 400, post(body))
            // 2.1 forms unchanged.
            assertEquals(200, post("""{"action":"zoom","id":13,"zoom":"in"}"""))
            assertEquals(400, post("""{"action":"zoom","id":14}"""))
            assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L, 13L), seen.map { it.id })
            assertEquals(2.5, seen[0].level!!, 0.0)
        } finally {
            tv.close()
        }
    }
}
