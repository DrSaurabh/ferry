package app.ferry.core.cast

import app.ferry.core.FerryJson
import app.ferry.core.http.HttpRequest
import app.ferry.core.http.HttpResponder
import app.ferry.core.http.MiniHttpConfig
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.model.CastRequest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A frozen record of the **2.1** TV (TV control API v2; plan CP219 [PS221]): `CastReceiverServer`, its
 * `ControlRequest` / `ControlValidation` and `TvStateV2` exactly as in `snapshot/v2.1-final` (1b6c588), copied into
 * `core/src/test` before Ph29a changed the real ones (control API v3). Mixed-version tests (`ControllerApi2Test`,
 * Ph29b; `LegacyCastReceiverV2Test`) run 2.2 phone code against it. **Do not update it when the real server or
 * models change**: it stands for TVs still on 2.1. The control/state models are frozen copies too (`Legacy…V2`), so
 * later 2.2 changes to the shared models cannot leak in; only [CastRequest] is shared (2.2 added one optional field,
 * which a 2.1 TV ignores the same way through `FerryJson.ignoreUnknownKeys`). The home-network peer rule (2.2 S1)
 * is the server default (loopback only), which is all a JVM test needs.
 */
class LegacyCastReceiverV2(
    private val sink: Sink,
    port: Int = 0,
) : java.io.Closeable {
    /** The 2.1 `CastSink`. */
    interface Sink {
        fun onCast(req: CastRequest, fromIp: String): Boolean
        fun onControl(c: LegacyControlRequestV2): LegacyControlResultV2
        fun state(): LegacyTvStateV2
    }

    private val server = MiniHttpServer(port, MiniHttpConfig(), 0)

    init {
        server.route("POST", CAST) { req, res -> exact(req, res, CAST) { cast(req, res) } }
        server.route("POST", CONTROL) { req, res -> exact(req, res, CONTROL) { control(req, res) } }
        server.route("GET", STATE) { req, res ->
            exact(req, res, STATE) {
                res.json(200, FerryJson.encodeToString(LegacyTvStateV2.serializer(), sink.state()))
            }
        }
    }

    fun start(): Int = server.start()

    override fun close() = server.close()

    private fun cast(req: HttpRequest, res: HttpResponder) {
        val c = parse(req, res, CastRequest.serializer()) ?: return
        val kindOk = c.kind == "video" || c.kind == "photos" || (c.kind == "document" && c.items.size == 1)
        val valid = kindOk && c.items.isNotEmpty() &&
            c.start in c.items.indices && c.intervalMs > 0 &&
            c.items.all { it.url.startsWith("http://") && it.name.isNotEmpty() }
        if (!valid) return bad(res, "invalid cast request")
        answer(res, sink.onCast(c, req.remoteIp))
    }

    private fun control(req: HttpRequest, res: HttpResponder) {
        val c = parse(req, res, LegacyControlRequestV2.serializer()) ?: return
        val problem = LegacyControlValidationV2.problem(c)
        if (problem != null) return bad(res, "invalid control request: $problem")
        val r = sink.onControl(c)
        if (r.applied) res.json(200, APPLIED) else res.json(409, """{"result":"ignored","why":"${r.why}"}""")
    }

    private fun answer(res: HttpResponder, accepted: Boolean) {
        if (accepted) res.json(200, OK) else res.json(409, """{"result":"error","message":"refused"}""")
    }

    private fun <T> parse(req: HttpRequest, res: HttpResponder, s: KSerializer<T>): T? {
        val body = req.body
        if (body == null || body.isEmpty()) {
            bad(res, "empty body")
            return null
        }
        return try {
            FerryJson.decodeFromString(s, String(body, Charsets.UTF_8))
        } catch (e: Exception) {
            bad(res, "bad JSON")
            null
        }
    }

    private fun bad(res: HttpResponder, msg: String) =
        res.json(400, """{"result":"error","message":"$msg"}""")

    private inline fun exact(req: HttpRequest, res: HttpResponder, path: String, body: () -> Unit) {
        if (req.path != path) res.json(404, """{"result":"error","message":"Not Found"}""") else body()
    }

    companion object {
        const val CAST = "/api/v1/cast"
        const val CONTROL = "/api/v1/control"
        const val STATE = "/api/v1/state"
        private const val OK = """{"ok":true}"""
        private const val APPLIED = """{"ok":true,"result":"applied"}"""
    }
}

/** 2.1 `ControlRequest` (frozen). */
@Serializable
data class LegacyControlRequestV2(
    val action: String,
    @SerialName("delta_ms") val deltaMs: Long? = null,
    @SerialName("interval_ms") val intervalMs: Long? = null,
    val id: Long? = null,
    val key: String? = null,
    @SerialName("position_ms") val positionMs: Long? = null,
    val zoom: String? = null,
    @SerialName("pan_dx") val panDx: Double? = null,
    @SerialName("pan_dy") val panDy: Double? = null,
    val volume: String? = null,
    val text: String? = null,
    val submit: Boolean? = null,
    val on: Boolean? = null,
    val kind: String? = null,
    val items: List<CastItemV2>? = null,
    val start: Int? = null,
    val source: String? = null,
) {
    /** 2.1 `CastItem` (frozen; no `taken_ms`). */
    @Serializable
    data class CastItemV2(val url: String, val name: String, val mime: String, val size: Long = -1)

    companion object {
        val ACTIONS = setOf("toggle", "play", "pause", "next", "prev", "seek", "stop", "interval")
        val KEYS = setOf("up", "down", "left", "right", "ok", "back", "home", "menu", "rewind", "ff")
        val ZOOMS = setOf("in", "out", "fit")
        val VOLUMES = setOf("up", "down", "mute", "unmute")
        val OPEN_KINDS = setOf("video", "photos", "document")
        const val MAX_TEXT = 200
    }
}

/** 2.1 `ControlResult` (frozen). */
data class LegacyControlResultV2(val applied: Boolean, val why: String? = null) {
    companion object {
        val APPLIED = LegacyControlResultV2(true)
        fun ignored(why: String) = LegacyControlResultV2(false, why)
    }
}

/** 2.1 `ControlValidation` (frozen). */
object LegacyControlValidationV2 {
    fun problem(c: LegacyControlRequestV2): String? = when (c.action) {
        "seek" -> if (c.deltaMs == null) "seek needs delta_ms" else null
        "interval" -> if (c.intervalMs == null || c.intervalMs <= 0) "interval needs interval_ms > 0" else null
        in LegacyControlRequestV2.ACTIONS -> null
        "key" -> if (c.key == null || c.key !in LegacyControlRequestV2.KEYS) "unknown key" else null
        "seek_to" -> if (c.positionMs == null || c.positionMs < 0) "seek_to needs position_ms >= 0" else null
        "zoom" -> zoomProblem(c)
        "volume" -> if (c.volume == null || c.volume !in LegacyControlRequestV2.VOLUMES) "unknown volume" else null
        "text" -> if (c.text == null || c.text.length > LegacyControlRequestV2.MAX_TEXT) "text needs text (<= 200 chars)" else null
        "shuffle", "date_line" -> if (c.on == null) "${c.action} needs on" else null
        "open" -> openProblem(c)
        else -> "unknown action"
    }

    private fun zoomProblem(c: LegacyControlRequestV2): String? {
        val pan = c.panDx != null || c.panDy != null
        if (c.zoom == null && !pan) return "zoom needs zoom or pan_dx/pan_dy"
        if (c.zoom != null && c.zoom !in LegacyControlRequestV2.ZOOMS) return "unknown zoom"
        val inRange = listOfNotNull(c.panDx, c.panDy).all { it in -1.0..1.0 }
        return if (inRange) null else "pan out of -1..1"
    }

    private fun openProblem(c: LegacyControlRequestV2): String? {
        val items = c.items
        if (c.kind == null || c.kind !in LegacyControlRequestV2.OPEN_KINDS) return "open needs kind video|photos|document"
        if (items.isNullOrEmpty()) return "open needs items"
        if ((c.start ?: 0) !in items.indices) return "start out of range"
        if (!items.all { it.url.startsWith("http://") && it.name.isNotEmpty() }) return "bad item"
        return null
    }
}

/** 2.1 `TvStateV2` (frozen; a 2.1 TV sends `api` 2; no `date_available`, `zoom {zoomable, level}`). */
@Serializable
data class LegacyTvStateV2(
    val api: Int = 1,
    val app: String? = null,
    val device: String? = null,
    val screen: String = "other",
    val kind: String = "idle",
    val source: String = "none",
    val title: String? = null,
    val index: Int = 0,
    val count: Int = 0,
    val playing: Boolean = false,
    @SerialName("position_ms") val positionMs: Long = 0,
    @SerialName("duration_ms") val durationMs: Long = 0,
    @SerialName("interval_ms") val intervalMs: Long = 0,
    val shuffle: Boolean = false,
    @SerialName("date_line") val dateLine: Boolean = false,
    val zoom: Zoom = Zoom(),
    val volume: Volume? = null,
    @SerialName("text_field") val textField: TextField? = null,
    val caps: Caps = Caps(),
    val page: Page? = null,
    @SerialName("time_ms") val timeMs: Long = 0,
) {
    @Serializable
    data class Zoom(val zoomable: Boolean = false, val level: Double = 1.0)

    @Serializable
    data class Volume(val level: Int = 0, val max: Int = 0, val muted: Boolean = false)

    @Serializable
    data class TextField(val label: String, val value: String)

    @Serializable
    data class Caps(
        @SerialName("avc_max") val avcMax: String? = null,
        @SerialName("hevc_max") val hevcMax: String? = null,
        val hevc10: Boolean = false,
        @SerialName("vp9_max") val vp9Max: String? = null,
    )

    @Serializable
    data class Page(val n: Int, val of: Int)
}
