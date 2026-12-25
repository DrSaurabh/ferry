package app.ferry.core.http

import app.ferry.core.Limits23

/**
 * Types of [MiniHttpServer] (plan §3.2, design §7).
 *
 * [path] is the raw (still percent-encoded) path without the query; handlers split it themselves, so a `+` or
 * `%2F` inside a file name is never misread. [query] values are decoded (UTF-8).
 */
class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    /** lower-case keys */
    val headers: Map<String, String>,
    val body: ByteArray?,
    val remoteIp: String,
    /**
     * 2.3: every pair in order; [query] keeps only one value per name (`p` is repeated in the `fs` calls). A value that
     * can't be decoded stays as it was sent, so a part of a place is never lost silently.
     */
    val queryAll: List<Pair<String, String>> = emptyList(),
)

/** A file that can be served with ranges. [etag] is the bare value (the server adds the quotes). */
interface RangeSource {
    val length: Long
    val etag: String
    fun openAt(offset: Long): java.io.InputStream
}

/** One response per request; a second call throws IllegalStateException. */
interface HttpResponder {
    fun json(code: Int, body: String)
    fun empty(code: Int)

    /**
     * GET/HEAD, 200/206/416, Accept-Ranges, ETag, If-Range. [extra] headers go on the 200/206 answer
     * (Ph32: copy responses carry `X-Ferry-Sha256`). 2.3: [src] is opened before anything is sent; if that throws,
     * the request can still be answered otherwise.
     */
    fun file(req: HttpRequest, src: RangeSource, name: String, mime: String, extra: List<Pair<String, String>> = emptyList())

    /** Ph32 (setup server, design §6.5): a small UTF-8 HTML page. */
    fun html(code: Int, body: String)

    /** Ph32 (setup server `/tv`): 302 to [location] (a path on the same server). */
    fun redirect(location: String)
}

fun interface Handler {
    fun handle(req: HttpRequest, res: HttpResponder)
}

/**
 * 2.3 (design §2.3): a route that gets its body as a stream ([MiniHttpServer.stream]). [length] = `Content-Length`.
 * [body] ends after [length] bytes; a connection that is cut or silent before that is an IOException, never an end.
 * An IOException that leaves the handler closes the connection without an answer.
 */
fun interface StreamHandler {
    fun handle(req: HttpRequest, length: Long, body: java.io.InputStream, res: HttpResponder)
}

/** 2.3: bodies being received at once by all stream routes of one server (above: 503 `busy`); [stallMs] without a byte = cut. */
data class StreamLimits(
    val perAddress: Int = Limits23.UPLOADS_PER_ADDRESS,
    val total: Int = Limits23.UPLOADS_TOTAL,
    val stallMs: Int = Limits23.UPLOAD_STALL_MS,
)

/** In-memory [RangeSource] (tests, small payloads). */
class BytesRangeSource(private val bytes: ByteArray, override val etag: String = "${bytes.size}") : RangeSource {
    override val length: Long get() = bytes.size.toLong()
    override fun openAt(offset: Long): java.io.InputStream =
        java.io.ByteArrayInputStream(bytes, offset.toInt(), bytes.size - offset.toInt())
}
