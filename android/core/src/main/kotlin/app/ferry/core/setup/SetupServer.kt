package app.ferry.core.setup

import app.ferry.core.http.Handler
import app.ferry.core.http.HttpRequest
import app.ferry.core.http.HttpResponder
import app.ferry.core.http.MiniHttpConfig
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.http.RangeSource
import app.ferry.core.net.HomePeerRule
import app.ferry.core.net.Refusal
import java.io.File
import java.io.InputStream
import java.net.InetAddress

/** A file on disk served with ranges (the phone's own APK, the kept PC zip). */
class FileRangeSource(private val file: File) : RangeSource {
    override val length: Long = file.length()
    override val etag: String = "${file.length()}-${file.lastModified()}"
    override fun openAt(offset: Long): InputStream = file.inputStream().also { s ->
        var left = offset
        while (left > 0) {
            val n = s.skip(left)
            if (n <= 0) break
            left -= n
        }
    }
}

/**
 * Ph32 (M1, M225, design §6.5): the phone's setup server. Runs only while More › Set up another device is on
 * screen (rule 8; the screen closes it). Serves exactly:
 * `/` (a small page with the links that work), `/Ferry.apk` (the phone's own installed APK; never when the
 * install is split, M225), `/tv` → 302 `/Ferry.apk` (short address for Downloader), `/Ferry-PC.zip` (only a zip
 * that [PcZipStore.servable] passed when the screen opened). Everything else → 404. S1 peer rule and the M202
 * Host/Origin guard come from [MiniHttpServer].
 */
class SetupServer(
    /** `applicationInfo.sourceDir`, or null when the install is split (`splitSourceDirs` non-empty, M225). */
    private val apk: File?,
    /** A zip [PcZipStore.servable] returned, or null. */
    private val pcZip: File?,
    port: Int = PORT,
    portFallback: Int = 0,
    log: (String) -> Unit = {},
    config: MiniHttpConfig = MiniHttpConfig(),
    peerFilter: (InetAddress) -> Refusal? = HomePeerRule.loopbackOnly,
    onRefused: (peer: String, reason: Refusal) -> Unit = { _, _ -> },
    /** `setup get path= result=` lines (written by the app's logger). */
    private val onServed: (path: String, result: String) -> Unit = { _, _ -> },
) : java.io.Closeable {
    private val server = MiniHttpServer(port, config, portFallback, peerFilter, onRefused = onRefused, log = log)

    init {
        server.route("GET", "/", Handler { req, res -> answer(req, res) })
    }

    fun start(): Int = server.start()

    override fun close() = server.close()

    private fun answer(req: HttpRequest, res: HttpResponder) {
        when (req.path) {
            "/" -> {
                res.html(200, SetupPage.html(apk != null, pcZip != null))
                onServed("/", "page")
            }
            "/tv" -> {
                res.redirect("/Ferry.apk")
                onServed("/tv", "redirect")
            }
            "/Ferry.apk" -> if (apk != null && apk.isFile) {
                res.file(req, FileRangeSource(apk), "Ferry.apk", "application/vnd.android.package-archive")
                onServed("/Ferry.apk", "ok")
            } else {
                res.html(404, SetupPage.missing(SetupPage.NO_APK))
                onServed("/Ferry.apk", if (apk == null) "split" else "missing")
            }
            "/Ferry-PC.zip" -> if (pcZip != null && pcZip.isFile) {
                res.file(req, FileRangeSource(pcZip), "Ferry-PC.zip", "application/zip")
                onServed("/Ferry-PC.zip", "ok")
            } else {
                res.html(404, SetupPage.missing(SetupPage.NO_ZIP))
                onServed("/Ferry-PC.zip", "missing")
            }
            else -> res.json(404, """{"result":"error","message":"Not Found"}""")
        }
    }

    companion object {
        const val PORT = 8767
    }
}

/** The setup server's page texts (plain words, no checksums: M225, rule 12). */
object SetupPage {
    const val NO_APK = "This phone's copy of Ferry can't be shared. Get Ferry from your PC instead."
    const val NO_ZIP = "The phone doesn't have the PC program yet. On the phone, tap “Get the PC program”."

    fun html(apk: Boolean, zip: Boolean): String {
        val links = StringBuilder()
        if (zip) {
            links.append("<p><a href=\"/Ferry-PC.zip\">Ferry for this PC (Windows)</a></p>")
            links.append("<p class=\"s\">Unzip it, then open Ferry.bat.</p>")
        } else {
            links.append("<p class=\"s\">").append(NO_ZIP).append("</p>")
        }
        if (apk) {
            links.append("<p><a href=\"/Ferry.apk\">Ferry for Android (phone or Fire TV)</a></p>")
        } else {
            links.append("<p class=\"s\">").append(NO_APK).append("</p>")
        }
        return page("Ferry", links.toString())
    }

    fun missing(text: String): String = page("Ferry", "<p class=\"s\">$text</p><p><a href=\"/\">Back</a></p>")

    private fun page(title: String, body: String): String =
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>$title</title>" +
            "<style>body{font-family:sans-serif;background:#0E1621;color:#E8EEF5;margin:2em;font-size:20px}" +
            "a{display:block;padding:1em;margin:.5em 0;background:#1E88E5;color:#fff;border-radius:12px;" +
            "text-decoration:none;font-size:24px}.s{color:#B8C4D2}</style></head><body><h1>Ferry</h1>" +
            body + "</body></html>"
}
