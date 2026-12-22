package app.ferry.core.setup

import app.ferry.core.util.Hex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * One GET answer for [PcZipFetch]; the app backs [HttpGetter] with [OkHttpGetter] (redirects followed), tests with a
 * fake. [length] = Content-Length, -1 when unknown. Also used by the TV's copy download ([app.ferry.core.cast.ReceivedFiles]).
 */
class Got(
    val code: Int,
    val finalUrl: String,
    val body: InputStream,
    val length: Long = -1,
    /** Answer header by name (case-insensitive); null when absent. */
    val header: (String) -> String? = { null },
) : Closeable {
    override fun close() = body.close()
}

fun interface HttpGetter {
    /** Throws IOException when offline. */
    fun get(url: String, accept: String): Got
}

/**
 * Ph32 (M1, CP241/H186, design §6.5, §9.3): with no PC known, the phone gets the PC zip from the latest public
 * GitHub release: one GET of the release JSON, one GET of the `Ferry-PC-<ver>.zip` asset (≤ [ZIP_MAX]), SHA-256
 * checked against the asset's API `digest` (`sha256:<hex>`). No digest, a mismatch or any failure → nothing kept
 * (the zip is never served). Asset names follow `pc/updater.py` (Ph31).
 */
object PcZipFetch {
    const val REPO = "DrSaurabh/ferry" // M227: same repo as pc/updater.py UPDATE_REPO
    const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    const val ZIP_MAX = 60L * 1024 * 1024
    const val API_MAX = 512 * 1024
    private val ZIP_RE = Regex("^Ferry-PC-(\\d+\\.\\d+\\.\\d+)\\.zip$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val json = Json { ignoreUnknownKeys = true }

    data class Release(val version: String, val name: String, val url: String, val size: Long, val sha256: String)

    /** [why] goes to the log line `setup pc_zip result=<why>`. */
    sealed class Result {
        /** [version] = the release version, or "pc" for a zip from the PC. */
        data class Ok(val file: File, val sha256: String, val version: String) : Result()
        data class Failed(val why: String) : Result()
    }

    private class Fail(val why: String) : Exception(why)

    /** Parses the release JSON; [Fail] for anything not exactly one zip with an https URL, a size and a digest. */
    fun parse(raw: String): Release {
        val rel = try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: throw Fail("bad_answer")
        val assets = (rel["assets"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: throw Fail("bad_answer")
        val zips = assets.filter { a -> (a.str("name"))?.let { ZIP_RE.matches(it) } == true }
        if (zips.size != 1) throw Fail("bad_answer")
        val z = zips[0]
        val name = z.str("name")!!
        val url = z.str("browser_download_url") ?: throw Fail("bad_answer")
        if (!url.startsWith("https://")) throw Fail("http_url")
        val size = (z["size"] as? JsonPrimitive)?.longOrNull ?: throw Fail("bad_answer")
        if (size <= 0 || size > ZIP_MAX) throw Fail("too_big")
        val digest = z.str("digest")?.lowercase() ?: throw Fail("no_digest")
        if (!digest.startsWith("sha256:")) throw Fail("no_digest")
        val hex = digest.removePrefix("sha256:")
        if (!HEX64.matches(hex)) throw Fail("bad_answer")
        return Release(ZIP_RE.find(name)!!.groupValues[1], name, url, size, hex)
    }

    /**
     * Downloads the latest release zip to [target] (through `target.part`); [Result.Ok] only when the SHA-256 of
     * the bytes equals the release digest. Any older [target] is replaced only on success.
     */
    fun fetch(get: HttpGetter, target: File): Result {
        val part = File(target.path + ".part")
        return try {
            val rel = parse(readSmall(get, LATEST_URL))
            val hex = download(get, rel, part)
            if (hex != rel.sha256) throw Fail("mismatch")
            target.delete()
            if (!part.renameTo(target)) throw Fail("disk")
            Result.Ok(target, hex, rel.version)
        } catch (e: Fail) {
            part.delete()
            Result.Failed(e.why)
        } catch (e: IOException) {
            part.delete()
            Result.Failed("offline")
        }
    }

    /** [fetch] into [store] and record the hash (M225). */
    fun fromGitHub(get: HttpGetter, store: PcZipStore): Result =
        fetch(get, store.zip).also { if (it is Result.Ok) store.remember(it.sha256) }

    /**
     * The connected PC's own zip (`GET /api/v1/pc-bundle`, B270/B338): home network, so plain http; 404 → "no_bundle".
     * The answer must say its length and deliver exactly that many bytes (≤ [ZIP_MAX]); the zip is kept with the
     * SHA-256 of what arrived (M225: served only while it still hashes to that).
     */
    fun fromPc(get: HttpGetter, bundleUrl: String, store: PcZipStore): Result {
        val part = File(store.zip.path + ".part")
        return try {
            var total = 0L
            val md = MessageDigest.getInstance("SHA-256")
            get.get(bundleUrl, "application/zip").use { g ->
                if (g.code == 404) throw Fail("no_bundle")
                if (g.code != 200) throw Fail("bad_answer")
                if (g.length <= 0) throw Fail("bad_answer")
                if (g.length > ZIP_MAX) throw Fail("too_big")
                part.parentFile?.mkdirs()
                part.outputStream().use { out ->
                    val b = ByteArray(64 * 1024)
                    while (true) {
                        val n = g.body.read(b)
                        if (n < 0) break
                        total += n
                        if (total > g.length) throw Fail("bad_answer")
                        md.update(b, 0, n)
                        out.write(b, 0, n)
                    }
                }
                if (total != g.length) throw Fail("offline") // cut short
            }
            val hex = Hex.encode(md.digest())
            store.zip.delete()
            if (!part.renameTo(store.zip)) throw Fail("disk")
            store.remember(hex)
            Result.Ok(store.zip, hex, "pc")
        } catch (e: Fail) {
            part.delete()
            Result.Failed(e.why)
        } catch (e: IOException) {
            part.delete()
            Result.Failed("offline")
        }
    }

    private fun readSmall(get: HttpGetter, url: String): String {
        get.get(url, "application/vnd.github+json").use { g ->
            when {
                g.code == 404 -> throw Fail("no_release")
                g.code != 200 -> throw Fail("bad_answer")
                !g.finalUrl.startsWith("https://") -> throw Fail("http_url")
            }
            val buf = java.io.ByteArrayOutputStream()
            val b = ByteArray(16 * 1024)
            while (true) {
                val n = g.body.read(b)
                if (n < 0) break
                buf.write(b, 0, n)
                if (buf.size() > API_MAX) throw Fail("too_big")
            }
            return buf.toString("UTF-8")
        }
    }

    private fun download(get: HttpGetter, rel: Release, part: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        get.get(rel.url, "application/octet-stream").use { g ->
            if (g.code != 200) throw Fail("bad_answer")
            if (!g.finalUrl.startsWith("https://")) throw Fail("http_url")
            part.parentFile?.mkdirs()
            part.outputStream().use { out ->
                val b = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = g.body.read(b)
                    if (n < 0) break
                    total += n
                    if (total > ZIP_MAX) throw Fail("too_big")
                    md.update(b, 0, n)
                    out.write(b, 0, n)
                }
            }
        }
        return Hex.encode(md.digest())
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
}

/**
 * M225: the phone keeps the PC zip it last got (from the PC's `/api/v1/pc-bundle` or [PcZipFetch]) with the
 * SHA-256 it was received with (`Ferry-PC.zip.sha256`). [servable] re-hashes when the setup screen opens and
 * gives the file only while it still matches.
 */
class PcZipStore(dir: File) {
    val zip = File(dir, "Ferry-PC.zip")
    private val sum = File(dir, "Ferry-PC.zip.sha256")

    /** Records [sha256] for the zip now at [zip] (call after a verified download). */
    fun remember(sha256: String) {
        sum.writeText(sha256.lowercase())
    }

    fun servable(): File? {
        if (!zip.isFile || !sum.isFile) return null
        val want = sum.readText().trim()
        return if (sha256(zip) == want) zip else null
    }

    companion object {
        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { i ->
                val b = ByteArray(64 * 1024)
                while (true) {
                    val n = i.read(b)
                    if (n < 0) break
                    md.update(b, 0, n)
                }
            }
            return Hex.encode(md.digest())
        }
    }
}
