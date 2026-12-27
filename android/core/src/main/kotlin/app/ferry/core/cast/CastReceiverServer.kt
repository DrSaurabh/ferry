package app.ferry.core.cast

import app.ferry.core.FerryJson
import app.ferry.core.http.HttpRequest
import app.ferry.core.http.HttpResponder
import app.ferry.core.http.MiniHttpConfig
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ControlResult
import app.ferry.core.model.ControlValidation
import app.ferry.core.model.TvStateV2
import app.ferry.core.net.HomePeerRule
import app.ferry.core.net.Refusal
import java.net.InetAddress
import kotlinx.serialization.KSerializer

/**
 * Implemented by the TV UI (design §5.5, §1; plan §3.3, §2.4). Called on server threads: forward to the UI through a
 * Channel/StateFlow and answer [state] from a @Volatile snapshot; never block on the main thread.
 * `false` from [onCast] = refused (409); [onControl] answers applied (200) or ignored with a reason (409).
 */
interface CastSink {
    fun onCast(req: CastRequest, fromIp: String): Boolean
    fun onControl(c: ControlRequest): ControlResult
    fun state(): TvStateV2
}

/**
 * TV side of casting (design §5.5): [MiniHttpServer] on TCP [port] (8766) with
 * `POST /api/v1/cast`, `POST /api/v1/control`, `GET /api/v1/state`. Bodies are JSON ≤ 64 KB (413 above, by the
 * server); malformed or invalid requests → 400 and the sink is not called.
 */
class CastReceiverServer(
    private val sink: CastSink,
    private val port: Int = 8766,
    private val log: (String) -> Unit = {},
    config: MiniHttpConfig = MiniHttpConfig(),
    /** S1 (design §7.1): the home-network rule (`HomeNetworks` in the app); loopback only by default. */
    peerFilter: (InetAddress) -> Refusal? = HomePeerRule.loopbackOnly,
    onRefused: (peer: String, reason: Refusal) -> Unit = { _, _ -> },
    /**
     * M201 (Ph29c): false while Ferry is not in front on the TV (the standby service keeps this server). Then only
     * `GET state` and `POST control {action:"front"}` reach the sink; casts and every other control → 409
     * `not_in_front`, so the cast sink is never driven without an activity. Default: always in front (2.1).
     */
    private val inFront: () -> Boolean = { true },
    /** 2.3 (CP310): `info`, `fs/…` and `upload`, also in standby: they only read or store files and show nothing. */
    routes: app.ferry.core.fs.FsRoutes? = null,
) : java.io.Closeable {
    private val server = MiniHttpServer(port, config, 0, peerFilter, onRefused = onRefused, log = log)

    init {
        routes?.install(server)
        server.route("POST", CAST) { req, res -> exact(req, res, CAST) { cast(req, res) } }
        server.route("POST", CONTROL) { req, res -> exact(req, res, CONTROL) { control(req, res) } }
        server.route("GET", STATE) { req, res ->
            exact(req, res, STATE) {
                res.json(200, FerryJson.encodeToString(TvStateV2.serializer(), sink.state()))
            }
        }
    }

    /** Starts the server and returns the bound port. */
    fun start(): Int = server.start()

    override fun close() = server.close()

    private fun cast(req: HttpRequest, res: HttpResponder) {
        val c = parse(req, res, CastRequest.serializer()) ?: return
        if (!inFront()) {
            log("cast ${c.kind} from ${c.from} refused: ${ControlV3.NOT_IN_FRONT}")
            return res.json(409, NOT_IN_FRONT_CAST)
        }
        val kindOk = c.kind == CastRequest.VIDEO || c.kind == CastRequest.PHOTOS ||
            ((c.kind == CastRequest.DOCUMENT || c.kind == CastRequest.COPY) && c.items.size == 1) // COPY: Ph32 (M2)
        val valid = kindOk && c.items.isNotEmpty() &&
            c.start in c.items.indices && c.intervalMs > 0 &&
            c.items.all { it.url.startsWith("http://") && it.name.isNotEmpty() }
        if (!valid) return bad(res, "invalid cast request")
        log("cast ${c.kind} ×${c.items.size} from ${c.from} (${req.remoteIp})")
        answer(res, sink.onCast(c, req.remoteIp))
    }

    private fun control(req: HttpRequest, res: HttpResponder) {
        val c = parse(req, res, ControlRequest.serializer()) ?: return
        // v3 bodies (2.2, design §5.3) by ControlV3's rules; 2.0/2.1 forms exactly as before.
        val problem = if (ControlV3.isV3(c)) ControlV3.problem(c) else ControlValidation.problem(c)
        if (problem != null) {
            log("control ${c.action} id=${c.id} refused: $problem")
            return bad(res, "invalid control request: $problem")
        }
        if (c.action != ControlV3.FRONT && !inFront()) {
            log("control ${c.action} id=${c.id} refused: ${ControlV3.NOT_IN_FRONT}")
            return res.json(409, NOT_IN_FRONT_CONTROL)
        }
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
        /** M201: `reason` for 2.2 readers; `why` / `message` keep the 2.1 phone's "ignored" / "refused" readings. */
        private const val NOT_IN_FRONT_CONTROL = """{"result":"ignored","why":"not_in_front","reason":"not_in_front"}"""
        private const val NOT_IN_FRONT_CAST = """{"result":"error","message":"refused","reason":"not_in_front"}"""
    }
}
