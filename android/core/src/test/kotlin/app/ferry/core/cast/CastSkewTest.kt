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

    /**
     * Ph29a (plan §1 "§0.3 mixed versions"): a 2.1 phone (control v2 bodies, frozen v2 state parser) against the 2.2
     * TV that reports `api:3`: every 2.1 body is still taken as before (none is mistaken for a v3 form), and the 2.1
     * parser reads the v3 state (api 3 ≥ 2, so its 2.1 controls stay on; the v3 fields are ignored).
     */
    @Test
    fun v2PhoneV3Tv(): Unit = runBlocking {
        val controls = Collections.synchronizedList(mutableListOf<ControlRequest>())
        val tv = CastReceiverServer(object : CastSink {
            override fun onCast(req: CastRequest, fromIp: String) = true
            override fun onControl(c: ControlRequest): ControlResult = ControlResult.APPLIED.also { controls += c }
            override fun state() = TvStateV2(
                api = ControlV3.API, screen = "player", kind = "video", source = "pc", title = "a.mp4", playing = true,
                positionMs = 9_000, durationMs = 60_000, zoom = app.ferry.core.model.ZoomInfo(true, 2.0, 1.0, 4.0, ControlV3.ZOOM_KIND_VIEW),
                volume = app.ferry.core.model.VolumeInfo(7, 15, false), speed = 1.5,
                loop = app.ferry.core.model.LoopInfo(2_000, 4_000), frameMs = 33,
            )
        }, 0)
        val port = tv.start()
        try {
            fun post(body: String): Int = http.newCall(
                Request.Builder().url("http://127.0.0.1:$port/api/v1/control").post(body.toRequestBody("application/json; charset=utf-8".toMediaType())).build(),
            ).execute().use { it.code }
            // The exact bodies a 2.1 phone sends (2.1 design §1.1).
            assertEquals(200, post("""{"action":"zoom","id":1,"zoom":"in"}"""))
            assertEquals(200, post("""{"action":"zoom","id":2,"pan_dx":0.2,"pan_dy":0}"""))
            assertEquals(200, post("""{"action":"volume","id":3,"volume":"up"}"""))
            assertEquals(200, post("""{"action":"seek_to","id":4,"position_ms":12000}"""))
            assertEquals(200, post("""{"action":"key","id":5,"key":"menu"}"""))
            assertEquals(listOf("zoom", "zoom", "volume", "seek_to", "key"), controls.map { it.action })
            assertEquals(false, controls.any { ControlV3.isV3(it) })
            val text = http.newCall(Request.Builder().url("http://127.0.0.1:$port/api/v1/state").build()).execute().use { it.body!!.string() }
            val old = FerryJson.decodeFromString(LegacyTvStateV2.serializer(), text)
            assertEquals(3, old.api)
            assertEquals("player", old.screen)
            assertEquals(9_000L, old.positionMs)
            assertEquals(LegacyTvStateV2.Zoom(true, 2.0), old.zoom)
            assertEquals(LegacyTvStateV2.Volume(7, 15, false), old.volume)
        } finally {
            tv.close()
        }
    }
    /**
     * 2.3 Ph56 (D§8.5, 8.6): a 2.2 phone while a 2.3 TV shows a text. The 2.2 parser is today's (state v3 has not
     * changed): it gets the pages of the chapter, the percent and `zoom.kind=text`; its Fit, its slider and its page
     * buttons (arrow keys) are taken as they are.
     */
    @Test
    fun v3PhoneReader23Tv(): Unit = runBlocking {
        val controls = Collections.synchronizedList(mutableListOf<ControlRequest>())
        val tv = CastReceiverServer(object : CastSink {
            override fun onCast(req: CastRequest, fromIp: String) = true
            override fun onControl(c: ControlRequest): ControlResult = ControlResult.APPLIED.also { controls += c }
            override fun state() = TvStateV2(
                api = ControlV3.API, screen = "doc", kind = "document", source = "pc", title = "notes.txt", index = 1, count = 8,
                zoom = app.ferry.core.model.ZoomInfo(true, 1.2, 0.8, 2.0, ControlV3.ZOOM_KIND_TEXT),
                page = app.ferry.core.model.PageInfo(5, 24), book = app.ferry.core.model.BookInfo("notes.txt", 34),
            )
        }, 0)
        val port = tv.start()
        try {
            fun post(body: String): Int = http.newCall(
                Request.Builder().url("http://127.0.0.1:$port/api/v1/control").post(body.toRequestBody("application/json; charset=utf-8".toMediaType())).build(),
            ).execute().use { it.code }
            assertEquals(200, post("""{"action":"zoom","id":1,"level":1.0}""")) // 2.2's Fit for text
            assertEquals(200, post("""{"action":"zoom","id":2,"zoom":"fit"}""")) // 2.1's
            assertEquals(200, post("""{"action":"zoom","id":3,"level":1.35}"""))
            assertEquals(200, post("""{"action":"key","id":4,"key":"right"}"""))
            assertEquals(listOf(1.0, null, 1.35, null), controls.map { it.level })
            assertEquals(listOf(null, "fit", null, null), controls.map { it.zoom })
            val st = CastClient(http, HostPort("127.0.0.1", port)).stateV2()
            assertEquals(app.ferry.core.model.PageInfo(5, 24), st.page)
            assertEquals(34, st.book?.percent)
            assertEquals("text", st.zoom.kind)
            val old = FerryJson.decodeFromString(LegacyTvStateV2.serializer(), http.newCall(Request.Builder().url("http://127.0.0.1:$port/api/v1/state").build()).execute().use { it.body!!.string() })
            assertEquals("doc", old.screen)
        } finally {
            tv.close()
        }
    }

    /**
     * Ph29c (M201, plan §1 "§0.3 mixed versions" [PS225]): a 2.1 phone against a 2.2 TV whose Ferry is not in front
     * (the standby listener answers): a cast and a 2.1 control → 409 `not_in_front` (the 2.1 phone reads "refused" /
     * "ignored"), the sink is never driven; `GET state` answers `foreground:false`; `front` still reaches the sink.
     */
    @Test
    fun v2PhoneBackgroundedV3Tv(): Unit = runBlocking {
        val controls = Collections.synchronizedList(mutableListOf<String>())
        val casts = Collections.synchronizedList(mutableListOf<String>())
        val tv = CastReceiverServer(object : CastSink {
            override fun onCast(req: CastRequest, fromIp: String) = true.also { casts += req.kind }
            override fun onControl(c: ControlRequest): ControlResult = ControlResult.APPLIED.also { controls += c.action }
            override fun state() = TvStateV2(api = ControlV3.API, foreground = false)
        }, 0, inFront = { false })
        val port = tv.start()
        try {
            fun post(path: String, body: String): Pair<Int, String> = http.newCall(
                Request.Builder().url("http://127.0.0.1:$port$path").post(body.toRequestBody("application/json; charset=utf-8".toMediaType())).build(),
            ).execute().use { it.code to it.body!!.string() }
            val cast = post("/api/v1/cast", """{"kind":"video","from":"vivo","interval_ms":5000,"start":0,
                "items":[{"url":"http://192.168.1.8:8767/c/abc/0/VID_1.mp4","name":"VID_1.mp4","mime":"video/mp4","size":123}]}""")
            assertEquals(409, cast.first)
            assertEquals(true, cast.second.contains("\"reason\":\"not_in_front\""))
            val ctl = post("/api/v1/control", """{"action":"toggle","id":1}""")
            assertEquals(409, ctl.first)
            assertEquals(true, ctl.second.contains("\"why\":\"not_in_front\""))
            // the 2.1 client reads it as an ignored command with that reason
            assertEquals(CastClient.Answer.Ignored("not_in_front"), CastClient(http, HostPort("127.0.0.1", port)).controlV2(ControlRequest(ControlRequest.PAUSE, id = 2)))
            assertEquals(emptyList<String>(), casts)
            assertEquals(emptyList<String>(), controls)
            // a malformed body is still a 400 (validation first)
            assertEquals(400, post("/api/v1/control", """{"action":"nope","id":3}""").first)
            // `front` reaches the sink
            assertEquals(200, post("/api/v1/control", """{"action":"front","id":4}""").first)
            assertEquals(listOf("front"), controls)
            val text = http.newCall(Request.Builder().url("http://127.0.0.1:$port/api/v1/state").build()).execute().use { it.body!!.string() }
            assertEquals(false, FerryJson.decodeFromString(TvStateV2.serializer(), text).foreground)
            assertEquals(3, FerryJson.decodeFromString(LegacyTvStateV2.serializer(), text).api)
        } finally {
            tv.close()
        }
    }
}
