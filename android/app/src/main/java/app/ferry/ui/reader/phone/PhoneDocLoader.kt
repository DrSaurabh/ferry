package app.ferry.ui.reader.phone

import android.content.Context
import android.net.Uri
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.download.DownloadSink
import app.ferry.core.download.HashingStream
import app.ferry.core.download.NoHashAnswer
import app.ferry.core.download.Verdict
import app.ferry.core.download.VerifiedDownload
import app.ferry.core.files.FileTypes
import app.ferry.core.model.OutFile
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.core.net.HashWait
import app.ferry.ui.reader.BookLoader
import app.ferry.ui.reader.DocCache
import app.ferry.core.reader.DocRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * 2.3 Ph57 (design §9, rule 0): brings one document into the phone's [DocCache]: copied, hashed on the way and compared with
 * the other device's own checksum; other bytes are fetched once more, then refused. "Couldn't be checked" isn't shown either.
 * Nothing is written on the other device, and nothing appears in Downloads.
 */
object PhoneDocLoader {
    const val MAX_DOC = 100L * 1024 * 1024
    private const val SPARE = 20L * 1024 * 1024

    sealed interface Got {
        class Ok(val doc: DocRef, val file: File) : Got
        /** [reason] is for the log; [text] may name the device (%1$s). */
        class Fail(val text: Int, val reason: String) : Got
    }

    fun max(open: FileTypes.Open): Long = if (open == FileTypes.Open.Book) BookLoader.MAX_BYTES else MAX_DOC

    /** [api]: the way to [d]'s own device, null = it isn't there. [onProgress]: bytes so far; the size = it is being checked. */
    suspend fun load(ctx: Context, cache: DocCache, api: FerryApi?, d: DocRef, onProgress: (Long) -> Unit): Got {
        val here = if (d.key != null) d.takeIf { cache.file(it).isFile } else cache.find(d)
        if (here != null) {
            cache.put(here)
            return Got.Ok(here, cache.file(here))
        }
        if (d.size > max(d.open)) return Got.Fail(R.string.doc_too_large, "too_large")
        if (cache.dir.apply { mkdirs() }.usableSpace < d.size + SPARE) return Got.Fail(R.string.doc_no_room, "full")
        val part = cache.newPart()
        try {
            return when {
                d.uri != null -> arrived(ctx, cache, d, part, onProgress)
                api == null || d.loc == null -> Got.Fail(R.string.doc_no_device, "gone")
                else -> fetch(cache, api, d, part, onProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppGraph.log("reader", "copy of a document failed: ${e.javaClass.simpleName}")
            return when {
                e is FerryException.NotEnoughSpace -> Got.Fail(R.string.doc_no_room, "full")
                e is FerryException.Http && e.code == 404 -> Got.Fail(R.string.doc_moved, "missing")
                e is FerryException.BadReply -> Got.Fail(R.string.doc_changed, "changed") // another length than the list said
                e is FerryException.Unreachable || e is FerryException.ConnectionLost || e is FerryException.Timeout ||
                    e is FerryException.Closed || e is FerryException.WrongDevice -> Got.Fail(R.string.doc_no_device, "gone")
                else -> Got.Fail(R.string.doc_failed, "failed")
            }
        } finally {
            part.delete() // kept ones have another name by now
        }
    }

    private suspend fun fetch(cache: DocCache, api: FerryApi, d: DocRef, part: File, onProgress: (Long) -> Unit): Got {
        val loc = d.loc!!
        val file = OutFile(0, d.name, d.size, d.mtimeMs.takeIf { it > 0 }, d.kind, api.fsFileUrl(loc))
        for (attempt in 1..2) {
            val sink = PartSink(part)
            api.download(file.url, d.size, sink, onProgress)
            val hex = sink.hex().lowercase()
            val ask = suspend {
                try {
                    api.fsHash(loc, HashWait.ms(d.size))
                } catch (e: FerryException.Http) { // it answered, but has no checksum of this file (any more)
                    throw NoHashAnswer("HTTP ${e.code}")
                }
            }
            val v = VerifiedDownload.verify(hex, file, ask, log = { AppGraph.log("reader", "check: a hash wasn't answered") })
            val result = when (v) {
                Verdict.Ok -> if (attempt > 1) "retry_ok" else "ok"
                Verdict.Mismatch -> "mismatch"
                Verdict.Changed, Verdict.Timeout, Verdict.Unverified -> "failed"
            }
            AppGraph.event("verify", "dir" to "down", "result" to result, "size" to d.size)
            when (v) {
                Verdict.Ok -> return cache.keep(part, d.copy(key = hex)).let { Got.Ok(it, cache.file(it)) }
                Verdict.Mismatch -> onProgress(0)
                Verdict.Changed -> return Got.Fail(R.string.doc_changed, "changed")
                Verdict.Timeout, Verdict.Unverified -> return Got.Fail(R.string.doc_not_checked, "no_hash")
            }
        }
        return Got.Fail(R.string.doc_not_intact, "hash")
    }

    /** A file that arrived here was checked when it came: it is only copied, its checksum becomes the key of its place. */
    private suspend fun arrived(ctx: Context, cache: DocCache, d: DocRef, part: File, onProgress: (Long) -> Unit): Got {
        val sink = PartSink(part)
        val job = currentCoroutineContext()
        val from = ctx.contentResolver.openInputStream(Uri.parse(d.uri)) ?: throw IOException("no stream")
        from.use { inp ->
            sink.open().use { out ->
                val buf = ByteArray(64 * 1024)
                var got = 0L
                while (true) {
                    job.ensureActive()
                    val n = inp.read(buf)
                    if (n < 0) break
                    got += n
                    if (got > max(d.open)) return Got.Fail(R.string.doc_too_large, "too_large")
                    out.write(buf, 0, n)
                    onProgress(got)
                }
            }
        }
        return cache.keep(part, d.copy(key = sink.hex().lowercase())).let { Got.Ok(it, cache.file(it)) }
    }

    /** The copy on its way; it is hashed while it is written. */
    private class PartSink(private val part: File) : DownloadSink {
        private var hashing: HashingStream? = null
        override fun open(): OutputStream = HashingStream(FileOutputStream(part)).also { hashing = it }
        override fun commit(): String = part.name
        override fun abort() { part.delete() }
        fun hex(): String = checkNotNull(hashing).hex()
    }
}
