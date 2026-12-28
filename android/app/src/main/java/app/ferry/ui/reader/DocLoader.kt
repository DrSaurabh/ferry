package app.ferry.ui.reader

import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.cast.CastFile
import app.ferry.core.cast.ReceivedFiles
import app.ferry.core.download.HashingStream
import app.ferry.core.download.Verdict
import app.ferry.ui.nav.Screen
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ph17b (design §4, T8), B7 (CS211, S2), on its own since 2.3 Ph55: brings a PDF or text file to the TV, into
 * `cacheDir/docs/` (≤ 100 MB; only the newest is kept), and checks it against the PC's or the phone's hash.
 */
object DocLoader {
    private const val MAX_BYTES = 100L * 1024 * 1024

    sealed interface Got {
        /** [key] = the file's SHA-256: the key of its reading place. */
        class Ok(val file: File, val key: String) : Got
        class Fail(val text: Int) : Got
    }

    suspend fun load(cacheDir: File, s: Screen.TvDoc, cast: Boolean, gone: AtomicBoolean): Got {
        val dir = File(cacheDir, "docs").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, if (s.kind == Screen.TvDoc.PDF) "doc.pdf" else "doc.txt")
        // Ph32 (M2): a document a phone copied to this TV (From phones row) — the TV's own checked copy, opened from
        // `files/received/` only (no other file: URL is taken).
        if (s.url.startsWith("file:")) {
            val src = try { File(java.net.URI(s.url)) } catch (e: Exception) { null }
            val received = ReceivedFiles.dir(AppGraph.app.filesDir).canonicalFile
            if (src == null || src.canonicalFile.parentFile != received || !src.isFile) {
                AppGraph.log("tv", "document refused: ${s.name} is not a received file")
                return Got.Fail(R.string.tv_doc_failed)
            }
            if (src.length() > MAX_BYTES) return Got.Fail(R.string.tv_doc_too_large)
            return try {
                val out = HashingStream(f.outputStream())
                out.use { o -> src.inputStream().use { it.copyTo(o) } }
                Got.Ok(f, out.hex().lowercase())
            } catch (e: IOException) {
                AppGraph.log("tv", "document copy failed: ${s.name}: $e")
                Got.Fail(R.string.tv_doc_failed)
            }
        }
        try {
            for (attempt in 1..2) { // B7 (CS211, S2): checked like a book; other bytes = once more, then said
                val (hex, phoneHash) = fetch(s, f, gone) ?: return Got.Fail(R.string.tv_doc_too_large)
                if (verdict(s, cast, f.length(), hex, phoneHash, attempt)) return Got.Ok(f, hex.lowercase())
                f.delete()
            }
            return Got.Fail(R.string.tv_doc_not_intact)
        } catch (e: IOException) {
            AppGraph.log("tv", "document download failed: ${logName(s) ?: "a file"}: $e")
            return Got.Fail(R.string.tv_doc_failed)
        } catch (e: IllegalArgumentException) {
            AppGraph.log("tv", "document URL refused: ${logName(s) ?: "a file"}: $e")
            return Got.Fail(R.string.tv_doc_failed)
        }
    }

    /** Downloads [s] to [f]: its SHA-256 and the phone's own hash of it (a 2.2 phone's cast), or null = too large. */
    private fun fetch(s: Screen.TvDoc, f: File, gone: AtomicBoolean): Pair<String, String?>? {
        AppGraph.httpClient().newCall(Request.Builder().url(s.url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("no body")
            var total = 0L
            val out = HashingStream(f.outputStream())
            var tooLarge = body.contentLength() > MAX_BYTES
            out.use {
                body.byteStream().use { inp ->
                    val buf = ByteArray(64 * 1024)
                    while (!tooLarge) {
                        if (gone.get()) throw IOException("the screen left") // no reading on for nobody
                        val n = inp.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) tooLarge = true else out.write(buf, 0, n)
                    }
                }
            }
            if (tooLarge) {
                f.delete()
                AppGraph.event("doc", "event" to "error", "kind" to s.kind, "error" to "too_large")
                return null
            }
            return out.hex() to resp.header(CastFile.HASH_HEADER)?.trim()?.lowercase()?.takeIf { it.length == 64 }
        }
    }

    private fun logName(s: Screen.TvDoc) = app.ferry.ui.tv.TvLook.logName(s.name, s.url)

    private fun fromADeviceInUse(url: String): Boolean = app.ferry.ui.tv.TvLook.owner(url) != null // 2.3 Ph54: or from a device the TV looks into

    /**
     * true = show it. Unlike a book (kept in the cache) a document is only looked at, so "couldn't check" (a 2.1 phone or
     * PC, the PC busy) still shows it, logged `unverified`; only other bytes than the original are refused.
     */
    private suspend fun verdict(s: Screen.TvDoc, cast: Boolean, size: Long, hex: String, phoneHash: String?, attempt: Int): Boolean {
        val v = when {
            cast -> if (phoneHash == null) Verdict.Unverified else if (phoneHash == hex) Verdict.Ok else Verdict.Mismatch
            // R205: only the PC that sent it can say (a phone may show a file of another PC than this TV is connected to).
            !fromADeviceInUse(s.url) -> Verdict.Unverified
            else -> BookLoader.askPc(hex, s.name, size, null, s.kind, s.url, BookLoader.fsLocOf(s.url), BookLoader.outboxIdOf(s.url), limitMs = 10_000)
        }
        val result = when (v) {
            Verdict.Ok -> if (attempt > 1) "retry_ok" else "ok"
            Verdict.Mismatch -> "mismatch"
            Verdict.Changed -> "mismatch" // replaced on the PC meanwhile: the second download gets the new one
            Verdict.Timeout, Verdict.Unverified -> "unverified"
        }
        AppGraph.event("verify", "dir" to "down", "result" to result, "size" to size, "name" to logName(s))
        return result != "mismatch"
    }
}
