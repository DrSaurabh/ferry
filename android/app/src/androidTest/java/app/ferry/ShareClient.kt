package app.ferry

import app.ferry.probe.Probe
import app.ferry.share.ShareState
import androidx.test.core.app.ActivityScenario
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 2.3 Ph47: another device as the phone's own server sees one, over loopback. */
object ShareClient {
    class Answer(val code: Int, val body: String) {
        override fun toString() = "$code $body"
    }

    private val http by lazy { Probe.http.newBuilder().apply { interceptors().clear() }.readTimeout(60, TimeUnit.SECONDS).build() }

    val port: Int? get() = (AppGraph.share.state.value as? ShareState.Open)?.port

    /** Ferry on the screen, answering other devices. */
    fun launch(open: String? = null): ActivityScenario<MainActivity> {
        val sc = LaunchHelpers.launch(open)
        SendHelpers.waitUntil("the phone answers", 15_000) { port != null }
        return sc
    }

    /** After a test: Ferry is closed, and its server, too, without the minute of waiting; the times are the product's again. */
    fun waitOff() {
        val r = AppGraph.share.rule
        val (grace, last) = r.graceMs to r.lastMs
        r.graceMs = 0
        r.lastMs = 0
        try {
            SendHelpers.waitUntil("not answering any more", 30_000) { AppGraph.share.state.value == ShareState.Off }
            AppGraph.share.seen()
        } finally {
            r.graceMs = grace
            r.lastMs = last
        }
    }

    fun get(path: String, host: String = "127.0.0.1", at: Int = 8766): Answer =
        http.newCall(Request.Builder().url("http://$host:$at/api/v1/$path").build()).execute().use { Answer(it.code, it.body!!.string()) }

    /** One file with its hash; [slowMs] = pause after each of 50 pieces. */
    fun send(name: String, bytes: ByteArray, batch: String, from: String = "Mia%27s%20phone", slowMs: Long = 0, mtime: Long = 1_551_789_296_000L): Answer {
        val whole = bytes + Probe.sha256(bytes).toByteArray()
        val body = object : RequestBody() {
            override fun contentType() = null
            override fun contentLength() = whole.size.toLong()
            override fun writeTo(sink: BufferedSink) {
                if (slowMs == 0L) {
                    sink.write(whole)
                    return
                }
                val piece = whole.size / 50 + 1
                for (i in whole.indices step piece) {
                    sink.write(whole, i, minOf(piece, whole.size - i))
                    sink.flush()
                    Thread.sleep(slowMs)
                }
            }
        }
        val url = okhttp3.HttpUrl.Builder().scheme("http").host("127.0.0.1").port(8766).addPathSegments("api/v1/upload")
            .addQueryParameter("name", name).addQueryParameter("size", "${bytes.size}").addQueryParameter("mtime", "$mtime").build()
        val r = Request.Builder().url(url).header("X-Ferry-Sha256", "trailer").header("X-Ferry-Batch", batch)
            .header("X-Ferry-Device", from).header("X-Ferry-Device-Type", "phone").header("X-Ferry-To", AppGraph.prefs.deviceId).post(body).build()
        return http.newCall(r).execute().use { Answer(it.code, it.body!!.string()) }
    }

    /** A bad line between two devices: the first [flips] uploads through it lose one bit of their file. */
    class Relay(private val to: Int, @Volatile var flips: Int) : Closeable {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val a = try { server.accept() } catch (e: java.io.IOException) { break }
                    val b = Socket("127.0.0.1", to)
                    thread(isDaemon = true) { pipe(a, b, true) }
                    thread(isDaemon = true) { pipe(b, a, false) }
                }
            }
        }

        private fun pipe(from: Socket, into: Socket, toServer: Boolean) {
            try {
                val buf = ByteArray(16 * 1024)
                var at = 0L
                var flip = false
                while (true) {
                    val n = from.getInputStream().read(buf)
                    if (n < 0) break
                    if (at == 0L && toServer && flips > 0 && String(buf, 0, n, Charsets.ISO_8859_1).startsWith("POST /api/v1/upload")) {
                        flips--
                        flip = true
                    }
                    if (flip && FLIP_AT in at until at + n) (FLIP_AT - at).toInt().let { buf[it] = (buf[it].toInt() xor 1).toByte() }
                    at += n
                    into.getOutputStream().write(buf, 0, n)
                }
                into.shutdownOutput()
            } catch (e: java.io.IOException) {
                runCatching { into.close() }
                runCatching { from.close() }
            }
        }

        override fun close() = server.close()

        private companion object {
            const val FLIP_AT = 4_000L // behind the head, in the middle of a small photo
        }
    }
}
