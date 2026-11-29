package app.ferry.core.cast

import app.ferry.core.FerryJson
import app.ferry.core.http.HttpRequest
import app.ferry.core.http.HttpResponder
import app.ferry.core.http.MiniHttpConfig
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CastState
import app.ferry.core.model.ControlRequest
import kotlinx.serialization.KSerializer

/**
 * A frozen record of the **2.0** TV (plan CP128/CP141 [PS21]): the `CastReceiverServer` validation and replies of
 * Ferry 2.0, copied into `core/src/test` before Ph16 changed the real server. Version-skew tests (`CastSkewTest`) run
 * the 2.1 phone client against it. Do not update it when the real server changes: it stands for TVs still on 2.0.
 */
class LegacyCastReceiver(
    private val sink: LegacyCastSink,
    port: Int = 0,
) : java.io.Closeable {
    /** The 2.0 sink: `false` = refused (409); the state is 2.0's [CastState]. */
    interface LegacyCastSink {
        fun onCast(req: CastRequest, fromIp: String): Boolean
        fun onControl(c: ControlRequest): Boolean
        fun state(): CastState
    }

    private val server = MiniHttpServer(port, MiniHttpConfig(), 0) {}

    init {
        server.route("POST", CAST) { req, res -> exact(req, res, CAST) { cast(req, res) } }
        server.route("POST", CONTROL) { req, res -> exact(req, res, CONTROL) { control(req, res) } }
        server.route("GET", STATE) { req, res ->
            exact(req, res, STATE) {
                res.json(200, FerryJson.encodeToString(CastState.serializer(), sink.state()))
            }
        }
    }

    fun start(): Int = server.start()

    override fun close() = server.close()

    private fun cast(req: HttpRequest, res: HttpResponder) {
        val c = parse(req, res, CastRequest.serializer()) ?: return
        val valid = (c.kind == "video" || c.kind == "photos") && c.items.isNotEmpty() &&
            c.start in c.items.indices && c.intervalMs > 0 &&
            c.items.all { it.url.startsWith("http://") && it.name.isNotEmpty() }
        if (!valid) return bad(res, "invalid cast request")
        answer(res, sink.onCast(c, req.remoteIp))
    }

    private fun control(req: HttpRequest, res: HttpResponder) {
        val c = parse(req, res, ControlRequest.serializer()) ?: return
        val valid = c.action in ACTIONS_20 &&
            (c.action != "seek" || c.deltaMs != null) &&
            (c.action != "interval" || (c.intervalMs != null && c.intervalMs > 0))
        if (!valid) return bad(res, "invalid control request")
        answer(res, sink.onControl(c))
    }

    private fun answer(res: HttpResponder, accepted: Boolean) {
        if (accepted) res.json(200, """{"ok":true}""") else res.json(409, """{"result":"error","message":"refused"}""")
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

    private fun bad(res: HttpResponder, msg: String) = res.json(400, """{"result":"error","message":"$msg"}""")

    private inline fun exact(req: HttpRequest, res: HttpResponder, path: String, body: () -> Unit) {
        if (req.path != path) res.json(404, """{"result":"error","message":"Not Found"}""") else body()
    }

    companion object {
        const val CAST = "/api/v1/cast"
        const val CONTROL = "/api/v1/control"
        const val STATE = "/api/v1/state"
        /** The 2.0 action set, frozen. */
        val ACTIONS_20 = setOf("toggle", "play", "pause", "next", "prev", "seek", "stop", "interval")
    }
}
