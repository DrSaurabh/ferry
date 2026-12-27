package app.ferry.core.cast

import app.ferry.core.http.Handler
import app.ferry.core.http.MiniHttpConfig
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.http.RangeSource
import app.ferry.core.net.HomePeerRule
import app.ferry.core.net.Refusal
import java.net.InetAddress
import app.ferry.core.util.PercentEncode
import app.ferry.core.util.Tokens

/** One file offered to the TV; `:app` backs [source] with `ContentRangeSource` (MediaStore). */
/**
 * [takenMs] (2.2, CO10): the photo's / video's `DATE_TAKEN`, sent with the cast item.
 * [sha256] (Ph32, S2, B381/B386): lower-case hex of the whole file when the phone hashed it (documents, books,
 * copies); served as `X-Ferry-Sha256: <hex>` so the TV can check what it downloaded. null = no header (2.1 answer).
 */
data class CastFile(
    val name: String,
    val mime: String,
    val source: RangeSource,
    val takenMs: Long? = null,
    val sha256: String? = null,
    /** 2.3 Ph50: works [sha256] out when it is needed: many large files are hashed one by one, each before its own copy. */
    val hash: (() -> String?)? = null,
) {
    /** The checksum, worked out on the first call (reads the whole file: not on the main thread). */
    val checked: String? by lazy { sha256 ?: hash?.invoke() }

    companion object {
        const val HASH_HEADER = "X-Ferry-Sha256"
    }
}

/**
 * Phone side of casting (design §6): serves only [items] at `/c/<token>/<index>/<percent-encoded name>`,
 * GET/HEAD with Range (via [MiniHttpServer], incl. the write watchdog [B12]). [token] is 128 random bits per
 * cast session; a wrong token, a bad or out-of-range index → 404. The name segment is only there so players
 * see a file name; it is not checked.
 *
 * Binds [port] (8767) or one of the next [portFallback] ports.
 */
class CastFileServer(
    private val items: List<CastFile>,
    private val port: Int = 8767,
    private val token: String = Tokens.random128(),
    private val portFallback: Int = 9,
    private val log: (String) -> Unit = {},
    config: MiniHttpConfig = MiniHttpConfig(),
    /** S1 (design §7.1): the home-network rule (`HomeNetworks` in the app); loopback only by default. */
    peerFilter: (InetAddress) -> Refusal? = HomePeerRule.loopbackOnly,
    onRefused: (peer: String, reason: Refusal) -> Unit = { _, _ -> },
) : java.io.Closeable {
    private val server = MiniHttpServer(port, config, portFallback, peerFilter, onRefused = onRefused, log = log)
    @Volatile private var boundPort = 0

    init {
        val h = Handler { req, res ->
            val item = find(req.path)
            if (item == null) {
                res.json(404, """{"result":"error","message":"Not Found"}""")
            } else {
                val extra = item.checked?.let { listOf(CastFile.HASH_HEADER to it) } ?: emptyList()
                res.file(req, item.source, item.name, item.mime, extra)
            }
        }
        server.route("GET", "/c/", h) // HEAD matches GET routes
    }

    /** Starts the server and returns the bound port. */
    fun start(): Int = server.start().also { boundPort = it }

    /** `http://<phoneIp>:<port>/c/<token>/<index>/<name>`; call after [start]. */
    fun urlFor(index: Int, phoneIp: String): String {
        check(boundPort != 0) { "start() first" }
        require(index in items.indices) { "no item $index" }
        return "http://$phoneIp:$boundPort/c/$token/$index/" + PercentEncode.utf8(items[index].name)
    }

    val activeConnections: Int get() = server.activeConnections

    override fun close() = server.close()

    /** `/c/<token>/<i>[/<name>]` → item, else null. */
    private fun find(path: String): CastFile? {
        val parts = path.removePrefix("/c/").split('/')
        if (parts.size < 2 || parts.size > 3 || parts[0] != token) return null
        val i = parts[1]
        if (i.isEmpty() || i.length > 6 || !i.all { it in '0'..'9' }) return null
        return items.getOrNull(i.toInt())
    }
}
