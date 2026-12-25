package app.ferry.core.net

import app.ferry.core.FerryJson
import app.ferry.core.HostPort
import app.ferry.core.download.DownloadSink
import app.ferry.core.download.HashAnswer
import app.ferry.core.download.SinkWriter
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsMkdirAnswer
import app.ferry.core.fs.FsMkdirRequest
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsRoots
import app.ferry.core.fs.FsRoutes
import app.ferry.core.fs.FsSearch
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.ShortcutAnswer
import app.ferry.core.fs.ShortcutTarget
import app.ferry.core.model.AppInfo
import app.ferry.core.model.CheckBatchReply
import app.ferry.core.model.CheckBatchRequest
import app.ferry.core.model.CheckFile
import app.ferry.core.model.ErrorReply
import app.ferry.core.model.LogsReply
import app.ferry.core.model.OutboxList
import app.ferry.core.model.PcCaps
import app.ferry.core.model.PcInfo
import app.ferry.core.model.UploadReply
import app.ferry.core.upload.OpenedSource
import app.ferry.core.upload.TrailerBody
import app.ferry.core.upload.UploadItem
import app.ferry.core.util.PercentEncode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The PC's HTTP API (design §2, §4.4). All failures are [FerryException]s. */
interface FerryApi {
    val base: HostPort

    /** Throws FerryException.OldPc when protocol < 2 [B15]. */
    suspend fun info(timeoutMs: Long = 5_000): PcInfo

    /** 60 s call timeout [B4]. */
    suspend fun checkBatch(files: List<CheckFile>): CheckBatchReply

    /** 2.1 (Ph14, M10): with `X-Ferry-Batch: <id>;0;<n>` when [batch] is known. Test fakes: the plain call. */
    suspend fun checkBatch(files: List<CheckFile>, batch: String?): CheckBatchReply = checkBatch(files)

    /** 2.2 (X3, Ph27b): check-batch against a chosen PC folder; null = the Ferry inbox (2.1 request). */
    suspend fun checkBatch(files: List<CheckFile>, batch: String?, dest: FsLoc?): CheckBatchReply = checkBatch(files, batch)

    suspend fun upload(item: UploadItem, opened: OpenedSource, onProgress: (Long) -> Unit): UploadReply

    /** 10 s call timeout [PB11]. */
    suspend fun outbox(): OutboxList

    /** null on 404; 10 s call timeout [PB11]. */
    suspend fun appInfo(): AppInfo?

    /** Streams [urlPath] into [sink] (contract in DownloadSink [PB17]); returns the committed name. */
    suspend fun download(urlPath: String, expectedSize: Long, sink: DownloadSink, onProgress: (Long) -> Unit): String

    /** For ExoPlayer / Coil. */
    fun absoluteUrl(urlPath: String): String

    /**
     * 2.2 (S2, M209(2)): `GET /api/v1/outbox/<id>/hash`; null = this PC has no hash endpoint (a 2.1 PC, M223:
     * the download is kept unverified as in 2.1). Default for test fakes: null.
     */
    suspend fun outboxHash(id: Int, timeoutMs: Long): HashAnswer? = null

    /**
     * 2.1 `POST /api/v1/logs` (plan §2.3): [body] = whole lines (≤ 512 KB) starting at [fromSeq]. A 2.0 PC (404)
     * throws [FerryException.LogsUnsupported]. Default for test fakes: unsupported.
     */
    suspend fun postLogs(fromSeq: Long?, body: String): LogsReply = throw FerryException.LogsUnsupported()

    // 2.2 PC explorer (Ph27a, design §8.4, plan §2.3). Test fakes: no explorer (Http 404).
    suspend fun fsRoots(): FsRoots = throw FerryException.Http(404, null)
    suspend fun fsList(loc: FsLoc, sort: FsSort = FsSort.Name, offset: Int = 0, limit: Int = 500): FsListing =
        throw FerryException.Http(404, null)
    suspend fun fsSearch(loc: FsLoc, q: String): FsSearch = throw FerryException.Http(404, null)
    /** 2.2 (X3, M234): `POST fs/mkdir {root, parts, name}`; an existing folder of that name is returned ("existed"). */
    suspend fun fsMkdir(loc: FsLoc, name: String): FsMkdirAnswer = throw FerryException.Http(404, null)

    /**
     * `GET fs/hash` (M209(2)); null = this PC has no explorer (never asked then). 2.3: [timeoutMs] from [HashWait] for the
     * whole call and for its silence; [fresh] = read the file now, whatever hash is remembered (design §7).
     */
    suspend fun fsHash(loc: FsLoc, timeoutMs: Long, fresh: Boolean = false): HashAnswer? = null

    /** 2.3 (design §6): where a shortcut leads; [FerryException.Shortcut] says why not. Only a PC with `shortcuts`. */
    suspend fun fsShortcut(loc: FsLoc): ShortcutTarget = throw FerryException.Http(404, null)

    /** Url paths (with query) for [download], ExoPlayer and Coil ([absoluteUrl]). */
    fun fsFileUrl(loc: FsLoc): String = FsUrls.path("api/v1/fs/file", loc)
    fun fsThumbUrl(loc: FsLoc, size: Int = 256): String = FsUrls.path("api/v1/fs/thumb", loc, "size" to size.toString())
}

/** `root=C&p=Photos&p=2024` query strings, encoded once here (UTF-8, every reserved char escaped). */
object FsUrls {
    fun path(path: String, loc: FsLoc, vararg extra: Pair<String, String>): String {
        val b = HttpUrl.Builder().scheme("http").host("h").addPathSegments(path).addQueryParameter("root", loc.root)
        for (p in loc.parts) b.addQueryParameter("p", p)
        for ((k, v) in extra) b.addQueryParameter(k, v)
        val u = b.build()
        return u.encodedPath + "?" + u.encodedQuery
    }
}

/**
 * [FerryApi] over OkHttp. Calls use enqueue + suspendCancellableCoroutine, so cancelling the coroutine
 * cancels the call and closes the socket (the PC then deletes its temp file). Replies are read on the
 * OkHttp thread before the coroutine resumes, so cancellation also covers reading the body.
 */
class FerryClient(
    http: OkHttpClient,
    override val base: HostPort,
    /** Tests of a silent stall shorten this (Ph2b, B24); the app always uses the default. */
    uploadReadTimeoutMs: Long = 10 * 60_000L,
    /**
     * 2.3 (rule 0, CP322): the id of the device this client is for: `X-Ferry-To` on `upload` and `check-batch`, so that
     * another device at the same address refuses before the first byte. null = not known (a 2.2 device).
     */
    private val to: String? = null,
) : FerryApi {
    /** Same pool and interceptors; a network interceptor marks "connection opened" for the error mapping. */
    private val http: OkHttpClient = http.newBuilder()
        .addNetworkInterceptor { chain ->
            chain.request().tag(CallTrace::class.java)?.connected = true
            chain.proceed(chain.request())
        }
        .build()

    /** check-batch may take a while on a big inbox [B4]. */
    private val checkHttp: OkHttpClient = this.http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    /** Only upload waits long for the reply: the PC may be hashing a same-named large file [PB11]. */
    private val uploadHttp: OkHttpClient =
        this.http.newBuilder().readTimeout(uploadReadTimeoutMs, TimeUnit.MILLISECONDS).build()

    /**
     * 2.2 (S2): the last `info` said the PC checks a hash trailer. The engine asks `info` before its first
     * upload ([UploadEngine] `ensureChecked`); without an answer yet, uploads go without trailer (2.1 body).
     */
    @Volatile var sha256Trailer = false
        private set

    @Volatile private var infoSeen = false

    override suspend fun info(timeoutMs: Long): PcInfo {
        val info = call(http, get("api/v1/info"), timeoutMs) { decode(it, PcInfo.serializer()) }
        if (info.app != "ferry") throw FerryException.BadReply("not a Ferry PC (app=${info.app})")
        if (info.protocol < 2) throw FerryException.OldPc(info.protocol)
        sha256Trailer = PcCaps.sha256Trailer(info)
        infoSeen = true
        return info
    }

    override suspend fun checkBatch(files: List<CheckFile>): CheckBatchReply = checkBatch(files, null)

    override suspend fun checkBatch(files: List<CheckFile>, batch: String?): CheckBatchReply = checkBatch(files, batch, null)

    override suspend fun checkBatch(files: List<CheckFile>, batch: String?, dest: FsLoc?): CheckBatchReply {
        val json = FerryJson.encodeToString(CheckBatchRequest.serializer(), CheckBatchRequest(files))
        val target = if (dest == null) url("api/v1/check-batch") else absoluteUrl(FsUrls.path("api/v1/check-batch", dest)).toHttpUrl()
        val req = Request.Builder().url(target).post(json.toRequestBody(JSON))
        if (batch != null) req.header(BATCH_HEADER, batch)
        if (to != null) req.header(FsRoutes.TO_HEADER, to)
        val reply = call(checkHttp, req, 60_000) { decode(it, CheckBatchReply.serializer()) }
        if (!reply.ok || reply.results.size != files.size) {
            throw FerryException.BadReply("check-batch: ok=${reply.ok}, ${reply.results.size} of ${files.size} results")
        }
        return reply
    }

    override suspend fun upload(item: UploadItem, opened: OpenedSource, onProgress: (Long) -> Unit): UploadReply {
        val u = HttpUrl.Builder().scheme("http").host(base.host).port(base.port)
            .addPathSegments("api/v1/upload")
            .addEncodedQueryParameter("name", PercentEncode.utf8(item.name))
            .addEncodedQueryParameter("size", item.size.toString())
        if (item.mtimeMs != null) u.addEncodedQueryParameter("mtime", item.mtimeMs.toString()) // omitted when unknown [B17]
        // 2.2 (X3, design §8.3): a chosen PC folder; none = the Ferry inbox (2.1 request).
        item.dest?.let { d ->
            u.addQueryParameter("root", d.root)
            for (p in d.parts) u.addQueryParameter("p", p)
        }
        val plain = StreamingBody(opened, item.size, onProgress)
        // 2.2 (S2/M209): hash trailer when the PC checks it; a 2.1 PC gets the 2.1 body (M223, row "Sent").
        val trailer = sha256Trailer
        val body: RequestBody = if (trailer) TrailerBody(plain) else plain
        val req = Request.Builder().url(u.build()).post(body)
        if (trailer) req.header(TrailerBody.HEADER, TrailerBody.HEADER_VALUE)
        metaHeaders(item.meta).forEach { (k, v) -> req.header(k, v) }
        if (to != null) req.header(FsRoutes.TO_HEADER, to)
        val reply = call(uploadHttp, req, 0, body as SentBody) {
            if (it.code == 403) throw noAccess(it)
            decode(it, UploadReply.serializer())
        }
        if (reply.result != "saved" && reply.result != "renamed" && reply.result != "skipped") {
            throw FerryException.BadReply("upload result ${reply.result}")
        }
        return reply
    }

    override suspend fun postLogs(fromSeq: Long?, body: String): LogsReply {
        val req = Request.Builder().url(url("api/v1/logs")).post(body.toRequestBody(TEXT))
        if (fromSeq != null) req.header(FerryHttp.LOG_FROM_HEADER, fromSeq.toString())
        return call(http, req, 30_000) {
            if (it.code == 404) throw FerryException.LogsUnsupported()
            decode(it, LogsReply.serializer())
        }
    }

    override suspend fun outbox(): OutboxList =
        call(http, get("api/v1/outbox"), 10_000) { decode(it, OutboxList.serializer()) }

    override suspend fun appInfo(): AppInfo? =
        call(http, get("api/v1/app"), 10_000) { if (it.code == 404) null else decode(it, AppInfo.serializer()) }

    override suspend fun download(urlPath: String, expectedSize: Long, sink: DownloadSink, onProgress: (Long) -> Unit): String {
        val req = Request.Builder().url(absoluteUrl(urlPath)).get()
        return call(http, req, 0) { resp ->
            if (resp.code != 200) throw httpError(resp)
            val body = resp.body ?: throw FerryException.BadReply("no body")
            val len = body.contentLength()
            if (len != expectedSize) throw FerryException.BadReply("length $len, expected $expectedSize")
            val w = SinkWriter(sink, expectedSize, onProgress) // close → compare → commit; failure → close → abort [PB17]
            try {
                w.start()
                body.byteStream().use { input ->
                    val buf = ByteArray(StreamingBody.CHUNK)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        w.write(buf, n)
                    }
                }
                w.finish()
            } catch (e: Throwable) {
                w.abort()
                throw e
            }
        }
    }

    override suspend fun outboxHash(id: Int, timeoutMs: Long): HashAnswer? {
        if (!infoSeen) info()
        if (!sha256Trailer) return null // a 2.1 PC: no hash endpoint (its outbox URL would read "hash" as a name)
        return call(patient(timeoutMs), get("api/v1/outbox/$id/hash"), timeoutMs) { resp ->
            if (resp.code != 200) throw httpError(resp)
            decode(resp, HashAnswer.serializer())
        }
    }

    override suspend fun fsRoots(): FsRoots =
        call(http, get("api/v1/fs/roots"), 10_000) { decode(it, FsRoots.serializer()) }

    override suspend fun fsList(loc: FsLoc, sort: FsSort, offset: Int, limit: Int): FsListing =
        call(http, getPath(FsUrls.path("api/v1/fs/list", loc, "sort" to sort.query, "offset" to offset.toString(),
            "limit" to limit.toString())), 15_000) { decode(it, FsListing.serializer()) }

    /** Design §8.2: the PC stops a search at 5 s; 20 s covers a slow answer. */
    override suspend fun fsSearch(loc: FsLoc, q: String): FsSearch =
        call(http, getPath(FsUrls.path("api/v1/fs/search", loc, "q" to q)), 20_000) { decode(it, FsSearch.serializer()) }

    override suspend fun fsMkdir(loc: FsLoc, name: String): FsMkdirAnswer {
        val json = FerryJson.encodeToString(FsMkdirRequest.serializer(), FsMkdirRequest(loc.root, loc.parts, name))
        val req = Request.Builder().url(url("api/v1/fs/mkdir")).post(json.toRequestBody(JSON))
        return call(http, req, 15_000) { decode(it, FsMkdirAnswer.serializer()) }
    }

    override suspend fun fsHash(loc: FsLoc, timeoutMs: Long, fresh: Boolean): HashAnswer? {
        val path = if (fresh) FsUrls.path("api/v1/fs/hash", loc, "fresh" to "1") else FsUrls.path("api/v1/fs/hash", loc)
        return call(patient(timeoutMs), getPath(path), timeoutMs) { decode(it, HashAnswer.serializer()) }
    }

    override suspend fun fsShortcut(loc: FsLoc): ShortcutTarget =
        call(http, getPath(FsUrls.path("api/v1/fs/shortcut", loc)), 15_000) { resp ->
            if (resp.code == 409) {
                val e = errorOf(resp)
                throw FerryException.Shortcut(e?.reason ?: "unreadable", e?.drive)
            }
            decode(resp, ShortcutAnswer.serializer()).target
        }

    override fun absoluteUrl(urlPath: String): String =
        "http://${base.host}:${base.port}" + (if (urlPath.startsWith("/")) urlPath else "/$urlPath")

    // ---------------------------------------------------------------- plumbing

    /** The other side reads a whole file before it answers with its hash: silence is allowed as long as the call. */
    private fun patient(ms: Long): OkHttpClient = http.newBuilder().readTimeout(ms, TimeUnit.MILLISECONDS).build()

    private fun url(path: String): HttpUrl =
        HttpUrl.Builder().scheme("http").host(base.host).port(base.port).addPathSegments(path).build()

    private fun get(path: String): Request.Builder = Request.Builder().url(url(path)).get()

    /** [pathAndQuery] already encoded ([FsUrls]). */
    private fun getPath(pathAndQuery: String): Request.Builder = Request.Builder().url(absoluteUrl(pathAndQuery)).get()

    /** Per-call facts for the error mapping (plan §3.4). */
    internal class CallTrace(val body: SentBody?) {
        @Volatile var connected = false
    }

    private suspend fun <T> call(
        client: OkHttpClient,
        builder: Request.Builder,
        callTimeoutMs: Long,
        body: SentBody? = null,
        read: (Response) -> T,
    ): T {
        val trace = CallTrace(body)
        val c: Call = client.newCall(builder.tag(CallTrace::class.java, trace).build())
        if (callTimeoutMs > 0) c.timeout().timeout(callTimeoutMs, TimeUnit.MILLISECONDS)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { c.cancel() }
            c.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resumeWithException(mapFailure(e, trace))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { Result.success(read(it)) }
                    } catch (e: IOException) {
                        Result.failure(mapFailure(e, trace))
                    } catch (e: IllegalArgumentException) { // incl. kotlinx SerializationException
                        Result.failure(FerryException.BadReply(e.message ?: e.toString()))
                    } catch (e: Throwable) {
                        Result.failure(e)
                    }
                    result.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
                }
            })
        }
    }

    private fun <T> decode(resp: Response, serializer: KSerializer<T>): T {
        if (resp.code != 200) throw httpError(resp)
        val text = resp.body?.string() ?: throw FerryException.BadReply("no body")
        return try {
            FerryJson.decodeFromString(serializer, text)
        } catch (e: IllegalArgumentException) {
            throw FerryException.BadReply("HTTP 200 but ${e.message?.take(200)}")
        }
    }

    private fun httpError(resp: Response): FerryException {
        if (resp.code == 507) return FerryException.DiskFull()
        return httpError(resp.code, errorOf(resp))
    }

    private fun errorOf(resp: Response): ErrorReply? = try {
        resp.body?.string()?.let { FerryJson.decodeFromString(ErrorReply.serializer(), it) }
    } catch (e: Exception) {
        null
    }

    /** 2.3: only an upload tells "may not save here" apart; for looking, `no_access` stays the PC's 403 of 2.2. */
    private fun noAccess(resp: Response): FerryException {
        val err = errorOf(resp)
        return if (err?.reason == "no_access") FerryException.NoAccess() else httpError(resp.code, err)
    }

    private fun httpError(code: Int, err: ErrorReply?): FerryException {
        if (code == 422 && err?.reason == "hash_mismatch") return FerryException.HashMismatch()
        if (code == 403 && err?.reason == "not_home_network") return FerryException.NotHome()
        if (code == 409 && err?.reason == "wrong_device") return FerryException.WrongDevice()
        if (code == 503 && err?.reason == "busy") return FerryException.Busy()
        if (code == 503 && err?.reason == "closed") return FerryException.Closed()
        if (code == 409 && err?.reason == "bad_destination") return FerryException.BadDestination(err.message)
        if (code == 409 && err?.reason == "bad_name") return FerryException.ProgramRefused(err.text ?: err.message)
        return FerryException.Http(code, err?.message)
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val TEXT = "text/plain; charset=utf-8".toMediaType()

        /** Plan §3.4 mapping. */
        internal fun mapFailure(e: IOException, trace: CallTrace): FerryException {
            var t: Throwable? = e
            while (t != null) { // SourceChanged thrown inside writeTo may come back wrapped [PB1]
                if (t is FerryException) return t
                t = t.cause
            }
            val body = trace.body
            val phase = when {
                !trace.connected -> "connect"
                body != null && !body.bodyFullySent -> "write"
                else -> "response"
            }
            return when {
                e is ConnectException || e is NoRouteToHostException || e is UnknownHostException ||
                    e is PortUnreachableException -> FerryException.Unreachable(e)
                e is SocketTimeoutException -> FerryException.Timeout(phase, e)
                e is InterruptedIOException && e.message == "timeout" -> FerryException.Timeout(phase, e)
                e is SocketException && isNoNetwork(e) -> FerryException.Unreachable(e)
                !trace.connected -> FerryException.Unreachable(e)
                else -> FerryException.ConnectionLost(body?.bodyFullySent ?: false, body?.bytesSent ?: 0L, e)
            }
        }

        private fun isNoNetwork(e: SocketException): Boolean {
            val m = e.message ?: return false
            return m.contains("ENETUNREACH") || m.contains("ENONET") || m.contains("Network is unreachable") ||
                m.contains("EHOSTUNREACH")
        }
    }
}

/** Upload headers of plan §2.7 (L5, M10); empty for files without [ItemMeta] (2.0 behaviour). Ph14. */
const val TAKEN_HEADER = "X-Ferry-Taken"
const val GPS_HEADER = "X-Ferry-Gps"
const val ORIGINAL_HEADER = "X-Ferry-Original"
const val BATCH_HEADER = "X-Ferry-Batch"

fun metaHeaders(meta: app.ferry.core.upload.ItemMeta?): List<Pair<String, String>> {
    if (meta == null) return emptyList()
    val out = ArrayList<Pair<String, String>>(4)
    if (meta.media) {
        meta.taken?.let { out += TAKEN_HEADER to it }
        out += GPS_HEADER to meta.gps.header
        out += ORIGINAL_HEADER to if (meta.original) "1" else "0"
    }
    meta.batch?.let { out += BATCH_HEADER to it }
    return out
}
