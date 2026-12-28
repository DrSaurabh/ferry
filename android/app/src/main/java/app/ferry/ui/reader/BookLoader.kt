package app.ferry.ui.reader

import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.cast.CastFile
import app.ferry.core.download.HashingStream
import app.ferry.core.download.VerifiedDownload
import app.ferry.core.net.HashWait
import app.ferry.core.download.Verdict
import app.ferry.core.epub.EpubBook
import app.ferry.core.epub.EpubResult
import app.ferry.core.epub.ZipFileAccess
import app.ferry.core.epub.ZipLimits
import app.ferry.core.model.OutFile
import app.ferry.ui.nav.Screen
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** What the reader shows while / after opening. */
sealed interface PagedUi {
    object Loading : PagedUi
    class Message(val text: Int) : PagedUi
    class Ready(val source: PagedSource) : PagedUi
}

/**
 * Ph30 (design §5.5, §7.2 S2): downloads a book into `cacheDir/books/` (≤ 300 MB), hashing while writing, checks it
 * against the PC (`fs/hash` or `outbox/<id>/hash`; a mismatch is downloaded once more, then refused; "couldn't check" =
 * not kept), keeps it as `<sha256>.epub` (the newest [KEEP] books stay) and opens it ([EpubBook], [OpfParser]).
 * A phone cast is checked against the phone's `X-Ferry-Sha256` header (Ph32, B386); a 2.1 phone sends none: kept
 * unverified, logged `verify why=phone`.
 */
object BookLoader {
    const val MAX_BYTES = 300L * 1024 * 1024
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    const val KEEP = 5

    fun dir(cacheDir: File) = File(cacheDir, "books").apply { mkdirs() }

    /** B7 (CS210): every download has its own part file (two may overlap); left-overs go at the next start (`AppGraph`). */
    fun newPart(cacheDir: File): File = File(dir(cacheDir), "download-${System.nanoTime()}.part")

    fun cached(cacheDir: File, key: String): File = File(dir(cacheDir), "$key.epub")

    suspend fun load(cacheDir: File, s: Screen.TvBook, gone: AtomicBoolean): PagedUi {
        val file = s.key?.let { cached(cacheDir, it) }?.takeIf { it.isFile } ?: when (val d = downloadChecked(cacheDir, s, gone)) {
            is Got.File -> d.file
            is Got.Fail -> return PagedUi.Message(d.text)
        }
        file.setLastModified(System.currentTimeMillis()) // the newest books stay in the cache
        return open(file, file.name.removeSuffix(".epub"), s.name, gone)
    }

    /** Opens the checked book [file] ([key] = its SHA-256); any thread but the main one. */
    fun open(file: File, key: String, name: String, gone: AtomicBoolean): PagedUi {
        val r = try {
            EpubBook.open(ZipFileAccess(file), ZipLimits(), OpfParser)
        } catch (e: IOException) { // ZipFile itself refused it
            EpubResult.BadZip(e.javaClass.simpleName)
        }
        val chapters = (r as? EpubResult.Ok)?.book?.spine?.size
        val why = when (r) {
            is EpubResult.TooBig -> r.why
            is EpubResult.BadZip -> r.why
            is EpubResult.ParseError -> r.why
            else -> null
        }
        val kv = listOfNotNull("event" to "open", "result" to r.logName, "kind" to "book", "size" to file.length(), chapters?.let { "chapters" to it }, why?.let { "why" to it })
        AppGraph.event("book", *kv.toTypedArray())
        BookProbe.result = r.logName
        return when (r) {
            is EpubResult.Ok -> {
                val session = BookSession(key, r.book, name)
                if (gone.get()) { // the reader left while this opened
                    session.close()
                    PagedUi.Message(R.string.tv_book_failed)
                } else PagedUi.Ready(session)
            }
            EpubResult.Drm -> PagedUi.Message(R.string.tv_book_locked)
            is EpubResult.TooBig -> PagedUi.Message(R.string.tv_book_too_big)
            is EpubResult.BadZip, is EpubResult.ParseError -> PagedUi.Message(R.string.tv_book_broken)
        }
    }

    private sealed interface Got {
        class File(val file: java.io.File) : Got
        class Fail(val text: Int) : Got
    }

    private suspend fun downloadChecked(cacheDir: File, s: Screen.TvBook, gone: AtomicBoolean): Got {
        val d = dir(cacheDir)
        val part = newPart(cacheDir)
        var mismatches = 0
        while (true) {
            var phoneHash: String? = null
            val hex = try {
                download(s.url, part, gone) { phoneHash = it } ?: return Got.Fail(R.string.tv_book_too_big)
            } catch (e: CancellationException) {
                part.delete()
                throw e
            } catch (e: Exception) { // IOException, IllegalArgumentException (bad URL)
                part.delete()
                AppGraph.log("tv", "book download failed: ${app.ferry.ui.tv.TvLook.logName(s.name, s.url) ?: "a book"}: $e")
                return Got.Fail(R.string.tv_book_failed)
            }
            val size = part.length()
            // A phone's `open` of a PC file carries only the URL: the outbox id / PC folder are read from it.
            val loc = s.fsLoc ?: if (s.key == null && !s.cast) fsLocOf(s.url) else null
            val oid = s.outboxId ?: if (s.key == null && !s.cast) outboxIdOf(s.url) else null
            val verdict: Verdict = when {
                s.key != null -> if (hex.equals(s.key, ignoreCase = true)) Verdict.Ok else Verdict.Changed
                loc != null || oid != null -> askPc(hex, s.name, if (s.size >= 0) s.size else size, s.mtimeMs, "book", s.url, loc, oid)
                // Ph32 (B386, closes B381): a 2.2 phone sends the book's hash; a 2.1 phone sends none.
                s.cast && phoneHash != null -> if (hex.equals(phoneHash, ignoreCase = true)) Verdict.Ok else Verdict.Mismatch
                s.cast -> Verdict.Unverified
                else -> Verdict.Timeout // a PC book but the PC went away: not checked = not kept (S2)
            }
            when (verdict) {
                Verdict.Ok -> AppGraph.event("verify", "dir" to "down", "result" to if (mismatches > 0) "retry_ok" else "ok", "size" to size)
                Verdict.Unverified -> AppGraph.event("verify", "dir" to "down", "result" to "unverified", "size" to size, "why" to if (s.cast) "phone" else "old_pc")
                Verdict.Mismatch -> {
                    part.delete()
                    AppGraph.event("verify", "dir" to "down", "result" to "mismatch", "size" to size, "name" to app.ferry.ui.tv.TvLook.logName(s.name, s.url))
                    if (++mismatches >= 2) {
                        AppGraph.event("verify", "dir" to "down", "result" to "failed", "size" to size, "name" to app.ferry.ui.tv.TvLook.logName(s.name, s.url))
                        return Got.Fail(R.string.tv_book_not_intact)
                    }
                    continue
                }
                Verdict.Changed -> {
                    part.delete()
                    AppGraph.event("verify", "dir" to "down", "result" to "failed", "size" to size, "why" to "changed")
                    return Got.Fail(R.string.tv_book_changed)
                }
                Verdict.Timeout -> {
                    part.delete()
                    AppGraph.event("verify", "dir" to "down", "result" to "failed", "size" to size, "why" to "timeout")
                    return Got.Fail(R.string.tv_book_not_checked)
                }
            }
            val dest = File(d, "${hex.lowercase()}.epub")
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) {
                part.delete()
                return Got.Fail(R.string.tv_book_failed)
            }
            trim(d, keep = dest)
            return Got.File(dest)
        }
    }

    /** S2: [hex] against the own hash of the PC (2.3: of the device the file comes from) of the file at [loc] / outbox [oid]; no PC = [Verdict.Timeout]. */
    suspend fun askPc(
        hex: String, name: String, size: Long, mtimeMs: Long?, kind: String, url: String,
        loc: app.ferry.core.fs.FsLoc?, oid: Int?, limitMs: Long = VerifiedDownload.waitLimitMs(size),
    ): Verdict {
        val api = app.ferry.ui.tv.TvLook.owner(url) ?: AppGraph.connection.api() ?: return Verdict.Timeout // 2.3 Ph54: the device it comes from
        val file = OutFile(oid ?: 0, app.ferry.ui.tv.TvLook.logName(name, url) ?: "a file", size, mtimeMs, kind, url)
        val log = { m: String -> AppGraph.log("tv", m) }
        return when {
            loc != null -> VerifiedDownload.verify(hex, file, { api.fsHash(loc, HashWait.ms(size)) }, limitMs, log = log)
            oid != null -> VerifiedDownload.verify(hex, file, { api.outboxHash(oid, HashWait.ms(size)) }, limitMs, log = log)
            else -> Verdict.Timeout
        }
    }

    /**
     * Downloads [url] to [part]; the SHA-256 (hex) of what was written, or null when it is over [MAX_BYTES].
     * [onHash] gets a valid `X-Ferry-Sha256` answer header (a 2.2 phone's cast, Ph32).
     */
    private fun download(url: String, part: File, gone: AtomicBoolean, onHash: (String) -> Unit = {}): String? {
        AppGraph.httpClient().newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.header(CastFile.HASH_HEADER)?.trim()?.lowercase()?.takeIf { HEX64.matches(it) }?.let(onHash)
            val body = resp.body ?: throw IOException("no body")
            if (body.contentLength() > MAX_BYTES) return null
            var total = 0L
            val out = HashingStream(part.outputStream())
            out.use {
                body.byteStream().use { inp ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (gone.get()) throw CancellationException("the reader left") // B7: no reading on for nobody
                        val n = inp.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) {
                            out.close()
                            part.delete()
                            return null
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            return out.hex()
        }
    }

    /** `…/api/v1/outbox/<id>/<name>` → id. */
    fun outboxIdOf(url: String): Int? = Regex("""/api/v1/outbox/(\d{1,9})(/|$)""").find(url)?.groupValues?.get(1)?.toIntOrNull()

    /** `…/api/v1/fs/file?root=T&p=Books&p=x.epub` → its [app.ferry.core.fs.FsLoc]. */
    fun fsLocOf(url: String): app.ferry.core.fs.FsLoc? {
        val u = url.toHttpUrlOrNull() ?: return null
        if (!u.encodedPath.endsWith("/api/v1/fs/file")) return null
        val root = u.queryParameter("root") ?: return null
        return app.ferry.core.fs.FsLoc(root, u.queryParameterValues("p").filterNotNull())
    }

    /** Only the newest [KEEP] books stay (by last open). */
    private fun trim(d: File, keep: File) {
        val books = d.listFiles { f -> f.name.endsWith(".epub") }.orEmpty().filter { it != keep }.sortedByDescending { it.lastModified() }
        books.drop(KEEP - 1).forEach { it.delete() }
    }
}

/** Test evidence: the last open result. */
object BookProbe {
    @Volatile var result: String? = null
}
