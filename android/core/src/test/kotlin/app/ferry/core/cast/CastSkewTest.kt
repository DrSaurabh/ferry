package app.ferry.core.cast

import app.ferry.core.FerryJson
import app.ferry.core.HostPort
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CastState
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ControlResult
import app.ferry.core.model.TvStateV2
import app.ferry.core.net.FerryHttp
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Collections

/**
 * Version skew (plan CP128, M15, §4.5): the 2.1 phone client against a 2.0 TV ([LegacyCastReceiver], frozen), and
 * 2.0-shaped phone requests against the 2.1 TV server.
 */
class CastSkewTest {
    private val http = FerryHttp.newClient(null, "vivo V2413")

    @Test
    fun newPhoneOldTv(): Unit = runBlocking {
        val controls = Collections.synchronizedList(mutableListOf<ControlRequest>())
        val old = LegacyCastReceiver(object : LegacyCastReceiver.LegacyCastSink {
            override fun onCast(req: CastRequest, fromIp: String) = true
            override fun onControl(c: ControlRequest): Boolean = true.also { controls += c }
            override fun state() = CastState("video", 0, 1, "a.mp4", true, 5_000, 60_000, 0)
        })
        val port = old.start()
        try {
            val client = CastClient(http, HostPort("127.0.0.1", port))
            val s = client.stateV2()
            assertEquals("no api in a 2.0 TV's state = 1", 1, s.api)
            assertEquals("video", s.kind)
            assertEquals(5_000L, s.positionMs)
            assertEquals(CastClient.Answer.OldTv, client.controlV2(ControlRequest(ControlRequest.OPEN, id = 1, kind = "video",
                items = listOf(CastItem("http://10.0.2.2:1/a.mp4", "a.mp4", "video/mp4")), source = "pc")))
            assertEquals(CastClient.Answer.OldTv, client.controlV2(ControlRequest(ControlRequest.KEY, id = 2, key = "up")))
            // 2.0 actions with the 2.1 extras (id) still work on a 2.0 TV (unknown keys ignored)
            assertEquals(CastClient.Answer.Applied, client.controlV2(ControlRequest(ControlRequest.PAUSE, id = 3)))
            assertEquals(ControlRequest.PAUSE, controls.single().action)
        } finally {
            old.close()
        }
    }

    @Test
    fun oldPhoneNewTv(): Unit = runBlocking {
        val controls = Collections.synchronizedList(mutableListOf<ControlRequest>())
        val tv = CastReceiverServer(object : CastSink {
            override fun onCast(req: CastRequest, fromIp: String) = true
            override fun onControl(c: ControlRequest): ControlResult = ControlResult.APPLIED.also { controls += c }
            override fun state() = TvStateV2(api = TvStateV2.API, screen = "player", kind = "video", source = "pc", title = "a.mp4", playing = true, positionMs = 9_000)
        }, 0)
        val port = tv.start()
        try {
            fun post(path: String, body: String): Int = http.newCall(
                Request.Builder().url("http://127.0.0.1:$port$path").post(body.toRequestBody("application/json; charset=utf-8".toMediaType())).build(),
            ).execute().use { it.code }
            // The exact bodies a 2.0 phone sends (design 2.0 §6).
            assertEquals(200, post("/api/v1/control", """{"action":"toggle"}"""))
            assertEquals(200, post("/api/v1/control", """{"action":"seek","delta_ms":-10000}"""))
            assertEquals(200, post("/api/v1/control", """{"action":"interval","interval_ms":3000}"""))
            assertEquals(200, post("/api/v1/cast", """{"kind":"video","from":"vivo","interval_ms":5000,"start":0,
                "items":[{"url":"http://192.168.1.8:8767/c/abc/0/VID_1.mp4","name":"VID_1.mp4","mime":"video/mp4","size":123}]}"""))
            assertEquals(listOf("toggle", "seek", "interval"), controls.map { it.action })
            // The 2.0 phone's state parser reads the 2.1 answer.
            val text = http.newCall(Request.Builder().url("http://127.0.0.1:$port/api/v1/state").build()).execute().use { it.body!!.string() }
            assertEquals(CastState("video", 0, 0, "a.mp4", true, 9_000, 0, 0), FerryJson.decodeFromString(CastState.serializer(), text))
        } finally {
            tv.close()
        }
    }
}
