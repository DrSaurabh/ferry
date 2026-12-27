package app.ferry.core.cast

import app.ferry.core.setup.HttpGetter
import app.ferry.core.util.Hex
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Ph32 (M2, S2 phone → TV, design §6.6/§7.2): the TV's copy of a file the phone offers (`kind:"copy"`), kept in
 * `files/received/`. Never overwrites (a free name "a (2).pdf" is chosen), ≤ [MAX_BYTES], and kept only when the
 * bytes hash to the phone's `X-Ferry-Sha256` header (B386): a mismatch is downloaded once more, then refused; no
 * header = not checked = not kept (S2). [onVerify] gets the `verify dir=copy result=` value
 * (ok | mismatch | retry_ok | failed). Blocking: call on an IO thread (the TV's `TvCopy`).
 */
object ReceivedFiles {
    const val MAX_BYTES = 2L * 1024 * 1024 * 1024
    const val DIR = "received"

    /** Left free on the TV after a copy (Android itself needs some). */
    const val SPARE_BYTES = 50L * 1024 * 1024
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    sealed class Result {
        data class Ok(val file: File, val sha256: String) : Result()

        /** [why] = failed (two mismatches) | no_hash | too_big | offline | bad_answer | disk. */
        data class Failed(val why: String) : Result()
    }

    private class Fail(val why: String) : Exception(why)

    fun dir(filesDir: File): File = File(filesDir, DIR)

    /** A plain file name: no folders, no control characters, no leading dots, ≤ 120 characters (extension kept). */
    fun cleanName(name: String): String {
        var n = name.substringAfterLast('/').substringAfterLast('\\')
            .filter { it >= ' ' && it != '\u007f' && it !in "<>:\"|?*" }
            .trim().trimStart('.')
        if (n.isEmpty()) n = "file"
        if (n.length > 120) {
            val ext = n.substringAfterLast('.', "").take(10)
            n = if (ext.isEmpty()) n.take(120) else n.take(120 - ext.length - 1) + "." + ext
        }
        return n
    }

    /** [name] in [dir], or "base (2).ext", "base (3).ext"… — the first that does not exist. */
    fun freeName(dir: File, name: String): File {
        val f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 2
        while (true) {
            val c = File(dir, "$base ($i)$ext")
            if (!c.exists()) return c
            i++
        }
    }

    /** A file in `files/received/` for the TV home's row **From other devices** (2.2: From phones) (design §6.6). */
    data class Entry(val file: File, val kind: String, val size: Long, val mtimeMs: Long)

    /** `apk` → the install flow (§7.4), `pdf` / `book` → open, `other` → shown, not opened. */
    fun kindOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "apk" -> "apk"
        "pdf" -> "pdf"
        "epub" -> "book"
        else -> "other"
    }

    /** Received files, newest first ([arrived]: 2.3, a file that was sent keeps its own old date); part files and hidden names are left out. */
    fun list(dir: File, arrived: (File) -> Long = { it.lastModified() }): List<Entry> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile && !it.name.startsWith(".") && !it.name.endsWith(".part") }
            .map { Entry(it, kindOf(it.name), it.length(), it.lastModified()) }
            .map { it to arrived(it.file) }.sortedWith(compareByDescending<Pair<Entry, Long>> { it.second }.thenBy { it.first.file.name }).map { it.first }

    /** [onProgress] (bytes written, the answer's length or −1) is called while the bytes arrive. */
    fun receive(
        get: HttpGetter, url: String, name: String, dir: File,
        free: () -> Long = { dir.usableSpace },
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        onVerify: (String) -> Unit = {},
    ): Result {
        val clean = cleanName(name)
        dir.mkdirs()
        val part = File(dir, ".copy-${System.nanoTime()}.part")
        return try {
            attempts(get, url, clean, dir, part, onVerify, onProgress, free)
        } catch (e: Fail) {
            Result.Failed(e.why)
        } catch (e: IOException) {
            Result.Failed("offline")
        } finally {
            part.delete()
        }
    }

    private fun attempts(
        get: HttpGetter, url: String, clean: String, dir: File, part: File, onVerify: (String) -> Unit,
        onProgress: (Long, Long) -> Unit, free: () -> Long,
    ): Result {
        var mismatches = 0
        while (true) {
            val (got, want) = download(get, url, part, onProgress, free)
            if (got == want) {
                onVerify(if (mismatches > 0) "retry_ok" else "ok")
                synchronized(this) {
                    val dest = freeName(dir, clean)
                    if (!part.renameTo(dest)) throw Fail("disk")
                    return Result.Ok(dest, got)
                }
            }
            part.delete()
            onVerify("mismatch")
            if (++mismatches >= 2) {
                onVerify("failed")
                return Result.Failed("failed")
            }
        }
    }

    /** (hash of the bytes written, the phone's hash). */
    private fun download(get: HttpGetter, url: String, part: File, onProgress: (Long, Long) -> Unit, free: () -> Long): Pair<String, String> {
        get.get(url, "*/*").use { g ->
            if (g.code != 200) throw Fail("bad_answer")
            val want = g.header(CastFile.HASH_HEADER)?.trim()?.lowercase()?.takeIf { HEX64.matches(it) }
                ?: throw Fail("no_hash")
            if (g.length > MAX_BYTES) throw Fail("too_big")
            // B7 (CO205): a full TV is not a lost connection: asked before the download, and every write error is "disk".
            if (g.length > 0 && g.length + SPARE_BYTES > free()) throw Fail("disk")
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            disk { part.outputStream() }.use { out ->
                val b = ByteArray(64 * 1024)
                while (true) {
                    val n = g.body.read(b)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) throw Fail("too_big")
                    md.update(b, 0, n)
                    disk { out.write(b, 0, n) }
                    onProgress(total, g.length)
                }
            }
            if (g.length >= 0 && total != g.length) throw IOException("cut short")
            return Hex.encode(md.digest()) to want
        }
    }

    private inline fun <T> disk(write: () -> T): T = try {
        write()
    } catch (e: IOException) {
        throw Fail("disk")
    }
}
