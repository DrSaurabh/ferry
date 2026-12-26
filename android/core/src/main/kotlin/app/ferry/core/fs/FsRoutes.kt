package app.ferry.core.fs

import app.ferry.core.FerryJson
import app.ferry.core.Limits23
import app.ferry.core.device.DeviceId
import app.ferry.core.device.DeviceName
import app.ferry.core.download.HashAnswer
import app.ferry.core.download.SinkWriter
import app.ferry.core.files.FileNames
import app.ferry.core.http.BytesRangeSource
import app.ferry.core.http.HttpRequest
import app.ferry.core.http.HttpResponder
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.http.RangeSource
import app.ferry.core.model.ErrorReply
import app.ferry.core.model.PcInfo
import app.ferry.core.model.UploadReply
import app.ferry.core.util.Hex
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.security.MessageDigest

/** One place others can look into (design §2.3, §3.3). It only lists, measures and opens for reading. */
interface FsSource {
    val root: FsRoot

    /** [parts] have passed [FsRoutes.location]; [limit] is 1..500. Throws [FsRefused], also for a file. */
    fun list(parts: List<String>, sort: FsSort, offset: Int, limit: Int): FsListing

    /** Only what [list] would show, looked up the same way; found out by really opening it. Throws [FsRefused]. */
    fun open(parts: List<String>): FsFile

    /** JPEG or PNG, [size] = wanted pixels; null → 404, the other side shows an icon. */
    fun thumb(parts: List<String>, size: Int): ByteArray? = null
}

/** [cacheKey] with [size] and [mtimeNs] says whether a remembered hash still counts. */
class FsFile(val name: String, val size: Long, val mtimeNs: Long, val cacheKey: String, val source: RangeSource)

/** An answer that is no: HTTP [status] and the `reason` of plan §2.1. */
class FsRefused(val status: Int, val reason: String, message: String = reason) : Exception(message)

/** Where uploads go. Everything except [Incoming.commit] is called by several uploads at once. */
interface UploadReceiver {
    /** Before the first byte: space (507 `disk_full`), access (403 `no_access`), size limit (413 `too_big`); null = come in. */
    fun check(m: IncomingFile): FsRefused?
    fun begin(m: IncomingFile): Incoming
}

/** One arriving file. After [commit] or [abort] nothing else is called; a failed [commit] is followed by [abort]. */
interface Incoming {
    fun write(b: ByteArray, n: Int)

    /** All bytes are there and hash to [sha256]: compare and place. One commit at a time per [FsRoutes]. */
    fun commit(sha256: String): Placed
    fun abort()
}

/**
 * [name] is already a plain file name ([FileNames.clean]); [batch] = `id;number;count` or null (group by the part before
 * the first `;`); [fromName] ("" = unknown) and [fromType] are for texts only, never for a decision.
 */
data class IncomingFile(val name: String, val size: Long, val mtimeMs: Long?, val batch: String?, val fromName: String, val fromType: String)

/** [result] = saved | renamed | skipped; [name] = the name it has now. */
data class Placed(val result: String, val name: String, val dateKept: Boolean)

/** Asked once at the start of every request; false → 503 `closed`. */
interface ShareGate {
    fun allow(req: HttpRequest, what: Work): Boolean
}

enum class Work { Info, List, Read, Upload }

/** What the owner shows and logs. Called on server threads: must be quick, must not throw. */
interface ShareEvents {
    /** [ip] listed, loaded or sent something (not `info`). */
    fun used(ip: String)
    fun recv(e: RecvEvent)

    /** Requests running now without `info`; calls come in order. */
    fun serving(n: Int)

    /** Ph47: a file of [size] bytes, or a part of it, goes out to [ip] now. */
    fun sends(ip: String, size: Long) {}

    /** Ph47: a request that [ShareGate.allow] let in is through, whatever became of it. */
    fun ended(req: HttpRequest, what: Work) {}
}

/**
 * Progress: both [placed] and [error] null, first with 0 bytes, then about four times a second. [error] = full | too_big |
 * hash | cut | no_access (as the log catalogue has it), else the reason of the answer.
 */
data class RecvEvent(val file: IncomingFile, val bytes: Long, val placed: Placed?, val error: String?)

/**
 * 2.3 (design §2, CP310): Ferry's shared API on a phone or TV: `info`, `fs/roots|list|file|hash|thumb` and `upload`,
 * [install]ed on any [MiniHttpServer]. Checks, limits, answers and errors are here; what there is to see comes from
 * [sources], where files go is the [receiver]'s (null = this device takes none). `testdata/v2.3/fs-contract.json` says what
 * every request is answered with. There is no call that deletes, renames or changes a file (rule 0).
 */
class FsRoutes(
    private val info: () -> PcInfo,
    private val sources: () -> List<FsSource>,
    private val note: () -> String?,
    private val receiver: UploadReceiver?,
    private val gate: ShareGate,
    private val on: ShareEvents,
) {
    private val placing = Any()
    private val hashes = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > Limits23.HASH_MEMORY_DEVICE
    }
    private val runningLock = Any()
    private var running = 0

    fun install(s: MiniHttpServer) {
        s.route("GET", INFO) { req, res -> answer(req, res, INFO, Work.Info) { info(res) } }
        s.route("GET", ROOTS) { req, res -> answer(req, res, ROOTS, Work.List) { roots(res) } }
        s.route("GET", LIST) { req, res -> answer(req, res, LIST, Work.List) { list(req, res) } }
        s.route("GET", FILE) { req, res -> answer(req, res, FILE, Work.Read) { file(req, res) } }
        s.route("GET", HASH) { req, res -> answer(req, res, HASH, Work.Read) { hash(req, res) } }
        s.route("GET", THUMB) { req, res -> answer(req, res, THUMB, Work.List) { thumb(req, res) } }
        if (receiver != null) s.stream("POST", UPLOAD) { req, length, body, res ->
            answer(req, res, UPLOAD, Work.Upload) { upload(receiver, req, length, body, res) }
        }
    }

    /** Exact path, gate, count, and [FsRefused] as its answer. */
    private fun answer(req: HttpRequest, res: HttpResponder, path: String, what: Work, block: () -> Unit) {
        if (req.path != path) return error(res, 404, "not_found")
        if (!gate.allow(req, what)) return error(res, 503, "closed")
        val counted = what != Work.Info
        if (counted) count(1)
        try {
            if (counted) on.used(req.remoteIp)
            block()
        } catch (e: FsRefused) {
            error(res, e.status, e.reason, e.message ?: e.reason)
        } finally {
            if (counted) count(-1)
            on.ended(req, what)
        }
    }

    private fun count(by: Int) = synchronized(runningLock) {
        running += by
        on.serving(running)
    }

    private fun error(res: HttpResponder, status: Int, reason: String, message: String = reason) =
        res.json(status, FerryJson.encodeToString(ErrorReply.serializer(), ErrorReply("error", message, reason)))

    // ------------------------------------------------------------------ looking

    private fun info(res: HttpResponder) = res.json(200, FerryJson.encodeToString(PcInfo.serializer(), info()))

    private fun roots(res: HttpResponder) =
        res.json(200, FerryJson.encodeToString(FsRoots.serializer(), FsRoots(sources().map { it.root }, note())))

    private fun list(req: HttpRequest, res: HttpResponder) {
        val (source, parts) = place(req)
        val sort = if (req.query["sort"] == FsSort.Date.query) FsSort.Date else FsSort.Name
        val offset = number(req, "offset", 0).coerceAtLeast(0)
        val limit = number(req, "limit", Limits23.LIST_LIMIT).coerceIn(1, Limits23.LIST_LIMIT)
        res.json(200, FerryJson.encodeToString(FsListing.serializer(), reading { source.list(parts, sort, offset, limit) }))
    }

    private fun file(req: HttpRequest, res: HttpResponder) {
        val (source, parts) = place(req)
        val f = reading { source.open(parts) }
        on.sends(req.remoteIp, f.size)
        res.file(req, Opened(f.source), f.name, FileNames.mime(f.name), FILE_HEADERS)
    }

    private fun thumb(req: HttpRequest, res: HttpResponder) {
        val (source, parts) = place(req)
        val size = number(req, "size", 256).coerceIn(32, 512)
        val b = reading { source.thumb(parts, size) } ?: throw notFound()
        val png = b.isNotEmpty() && b[0] == 0x89.toByte()
        res.file(req, BytesRangeSource(b), "thumb", if (png) "image/png" else "image/jpeg", THUMB_HEADERS)
    }

    /** Remembered by key, size and date; `fresh=1` reads the file whatever is remembered (design §7: the delete check). */
    private fun hash(req: HttpRequest, res: HttpResponder) {
        val (source, parts) = place(req)
        val f = reading { source.open(parts) }
        val key = source.root.id + "\u0000" + f.cacheKey + "\u0000" + f.size + "\u0000" + f.mtimeNs
        val known = if (req.query["fresh"] == "1") null else synchronized(hashes) { hashes[key] }
        val sha = known ?: reading {
            val md = MessageDigest.getInstance("SHA-256")
            var n = 0L
            f.source.openAt(0).use { input ->
                val buf = ByteArray(BUFFER)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    md.update(buf, 0, r)
                    n += r
                }
            }
            if (n != f.size) throw notFound() // it changed under the reader: this file isn't there any more
            Hex.encode(md.digest()).also { synchronized(hashes) { hashes[key] = it } }
        }
        res.json(200, FerryJson.encodeToString(HashAnswer.serializer(), HashAnswer(sha, f.size, f.mtimeNs)))
    }

    private fun place(req: HttpRequest): Pair<FsSource, List<String>> {
        val loc = location(req)
        val source = sources().firstOrNull { it.root.id == loc.root } ?: throw FsRefused(404, "no_such_root")
        return source to loc.parts
    }

    private fun number(req: HttpRequest, key: String, default: Int): Int {
        val v = req.query[key]
        if (v.isNullOrEmpty()) return default
        return v.toIntOrNull() ?: throw FsRefused(400, "bad_request")
    }

    /** A source that fails is an answer, without the text of the exception: it may hold somebody's file name. */
    private inline fun <T> reading(block: () -> T): T = try {
        block()
    } catch (e: FsRefused) {
        throw e
    } catch (e: SecurityException) {
        throw FsRefused(403, "no_access")
    } catch (e: IOException) {
        throw notFound()
    } catch (e: Exception) {
        throw FsRefused(500, "failed", e.javaClass.simpleName)
    }

    /** Opening happens before the head of the answer is sent ([HttpResponder.file]), so a refusal is still an answer. */
    private inner class Opened(private val src: RangeSource) : RangeSource {
        override val length get() = src.length
        override val etag get() = src.etag
        override fun openAt(offset: Long): InputStream = reading { src.openAt(offset) }
    }

    // ------------------------------------------------------------------ receiving

    /** Order of plan §2.2; the caller has asked the gate. Whatever goes wrong after `begin` → `abort`, nothing is kept. */
    private fun upload(to: UploadReceiver, req: HttpRequest, length: Long, body: InputStream, res: HttpResponder) {
        if (DeviceId.wrongDevice(info().id, req.headers[TO])) throw FsRefused(409, "wrong_device")
        val size = req.query["size"]?.toLongOrNull()
        if (!req.headers[SHA].equals("trailer", ignoreCase = true) || req.query["name"].isNullOrEmpty() ||
            size == null || size < 0 || size != length - Limits23.TRAILER_LEN) throw FsRefused(400, "bad_request")
        if (req.queryAll.any { it.first == "root" || it.first == "p" }) throw FsRefused(409, "bad_destination")
        val m = IncomingFile(
            FileNames.clean(req.query.getValue("name")), size, req.query["mtime"]?.toLongOrNull(),
            batch(req), DeviceName.clean(req.headers[DEVICE]?.let(::unquote)),
            req.headers[DEVICE_TYPE]?.takeIf { it in TYPES }.orEmpty(),
        )
        var got = 0L
        var target: Incoming? = null
        var done = false
        try {
            to.check(m)?.let { throw it }
            val t = storing { to.begin(m) }
            target = t
            on.recv(RecvEvent(m, 0, null, null))
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(BUFFER)
            var told = System.nanoTime()
            while (got < size) {
                val n = body.read(buf, 0, minOf(buf.size.toLong(), size - got).toInt())
                if (n < 0) throw IOException("body ended")
                md.update(buf, 0, n)
                storing { t.write(buf, n) }
                got += n
                val now = System.nanoTime()
                if (now - told > PROGRESS_NS) {
                    told = now
                    on.recv(RecvEvent(m, got, null, null))
                }
            }
            val sha = Hex.encode(md.digest())
            if (trailer(body) != sha) throw FsRefused(422, "hash_mismatch", "The file arrived damaged. Nothing was kept.")
            val placed = synchronized(placing) { storing { t.commit(sha) } }
            done = true
            on.recv(RecvEvent(m, got, placed, null))
            res.json(200, FerryJson.encodeToString(UploadReply.serializer(),
                UploadReply(placed.result, placed.name, size, verified = true, dateKept = placed.dateKept)))
        } catch (e: Throwable) {
            if (!done) { // after the commit only the answer got lost: the file stays
                try {
                    target?.abort()
                } catch (x: Exception) {
                    // the receiver clears its leftovers at the next start
                }
                on.recv(RecvEvent(m, got, null, code(e)))
            }
            throw e
        }
    }

    private fun trailer(body: InputStream): String {
        val b = ByteArray(Limits23.TRAILER_LEN)
        var n = 0
        while (n < b.size) {
            val r = body.read(b, n, b.size - n)
            if (r < 0) throw IOException("body ended")
            n += r
        }
        return String(b, Charsets.ISO_8859_1)
    }

    /** The receiver's own trouble is an answer; only an IOException of the connection closes it without one. */
    private inline fun <T> storing(block: () -> T): T = try {
        block()
    } catch (e: FsRefused) {
        throw e
    } catch (e: SecurityException) {
        throw FsRefused(403, "no_access")
    } catch (e: Exception) {
        throw if (SinkWriter.isNoSpace(e)) FsRefused(507, "disk_full") else FsRefused(500, "not_saved", e.javaClass.simpleName)
    }

    private fun code(e: Throwable): String = when (e) {
        is FsRefused -> when (e.reason) {
            "disk_full" -> "full"
            "hash_mismatch" -> "hash"
            else -> e.reason
        }
        is IOException -> "cut"
        else -> "error"
    }

    private fun unquote(s: String): String = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (e: IllegalArgumentException) {
        s
    }

    companion object {
        const val INFO = "/api/v1/info"
        const val ROOTS = "/api/v1/fs/roots"
        const val LIST = "/api/v1/fs/list"
        const val FILE = "/api/v1/fs/file"
        const val HASH = "/api/v1/fs/hash"
        const val THUMB = "/api/v1/fs/thumb"
        const val UPLOAD = "/api/v1/upload"
        const val TO_HEADER = "X-Ferry-To"

        private const val TO = "x-ferry-to"
        private const val SHA = "x-ferry-sha256"
        private const val BATCH = "x-ferry-batch"
        private const val DEVICE = "x-ferry-device"
        private const val DEVICE_TYPE = "x-ferry-device-type"
        private const val BUFFER = 64 * 1024
        private const val PROGRESS_NS = 250_000_000L
        private val TYPES = setOf("pc", "phone", "tv")
        private val RX_BATCH = Regex("[0-9A-Za-z]{1,16};\\d{1,7};\\d{1,7}")

        /** Clause 13 of rule 0, as on the PC: a web page among the files can't act as a page of this device. */
        private val FILE_HEADERS = listOf("X-Content-Type-Options" to "nosniff", "Content-Security-Policy" to "sandbox")
        private val THUMB_HEADERS = listOf("Cache-Control" to "max-age=300")

        /** `id;number;count` of an upload; null when there is none (or something else). */
        fun batch(req: HttpRequest): String? = req.headers[BATCH]?.takeIf { RX_BATCH.matches(it) }

        private fun notFound() = FsRefused(404, "not_found")

        /**
         * Rule 0, clause 10, before any source sees them: `root` and every `p`, each one name. No way up or out, nothing
         * hidden (404: it isn't there), limits as on the PC. A source must still look the names up in its own list.
         */
        fun location(req: HttpRequest): FsLoc {
            val parts = req.queryAll.filter { it.first == "p" }.map { it.second }
            if (parts.size > Limits23.MAX_PARTS || parts.sumOf { it.length + 1 } > Limits23.MAX_PATH_CHARS)
                throw FsRefused(400, "path_too_long")
            for (p in parts) {
                if (p.isEmpty() || p == "." || p == ".." || p.length > Limits23.MAX_PART_UNITS ||
                    p.any { it < ' ' || it == '\u007f' || it == '/' || it == '\\' }) throw FsRefused(400, "bad_name")
            }
            if (parts.any { it[0] == '.' }) throw notFound()
            return FsLoc(req.query["root"].orEmpty(), parts)
        }
    }
}
