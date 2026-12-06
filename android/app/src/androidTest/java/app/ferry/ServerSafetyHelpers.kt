package app.ferry

import android.graphics.Bitmap
import android.graphics.Color
import app.ferry.core.cast.CastFile
import app.ferry.core.cast.CastFileServer
import app.ferry.core.http.BytesRangeSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** Ph21b helpers: a phone cast file server with the app's real S1 rule, and raw HTTP on a socket. */
object ServerSafetyHelpers {
    /** A small real JPEG made on the device (no fixture needed). */
    val jpeg: ByteArray by lazy {
        val b = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 120, 200)) }
        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    /** `CastFileServer` on a free port with `HomeNetworks`' rule, exactly as `CastService` builds it. */
    fun <T> withFileServer(block: (CastFileServer) -> T): T {
        val home = AppGraph.homeNetworks
        val srv = CastFileServer(
            listOf(CastFile("photo.jpg", "image/jpeg", BytesRangeSource(jpeg, "ph21b"))), port = 0, portFallback = 0,
            peerFilter = home::decide, onRefused = home.refusedBy("cast"),
        )
        home.acquire()
        try {
            srv.start()
            return block(srv)
        } finally {
            srv.close()
            home.release()
        }
    }

    class Reply(val code: Int, val head: String, val body: String)

    /** Writes [request] (+ [body]) at once, then reads the whole answer (the client never waits, M246). */
    fun raw(host: String, port: Int, request: String, body: ByteArray = ByteArray(0)): Reply {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 5_000)
            s.soTimeout = 10_000
            try {
                s.getOutputStream().apply { write(request.toByteArray(Charsets.ISO_8859_1)); write(body); flush() }
            } catch (e: IOException) {
                // answered and half-closed while we were still sending: read the answer
            }
            val all = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = try { s.getInputStream().read(buf) } catch (e: IOException) { if (all.size() > 0) -1 else throw e }
                if (n < 0) break
                all.write(buf, 0, n)
            }
            val text = String(all.toByteArray(), Charsets.UTF_8)
            val end = text.indexOf("\r\n\r\n")
            check(end > 0) { "no HTTP answer from $host:$port: '${text.take(80)}'" }
            return Reply(text.substring(9, 12).toInt(), text.substring(0, end), text.substring(end + 4))
        }
    }

}
