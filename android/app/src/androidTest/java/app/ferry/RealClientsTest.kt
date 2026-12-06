package app.ferry

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.FerryJson
import app.ferry.core.model.OutFile
import app.ferry.core.model.OutboxList
import app.ferry.probe.Probe
import app.ferry.ui.tv.TvThumbnails
import coil.request.SuccessResult
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite (Ph21b; M249, M202): the real clients Ferry and 2.1 devices use still reach the 2.2 servers with 200
 * after the Host/Origin rule — OkHttp (the shared client), ExoPlayer's `DefaultHttpDataSource` and the app's
 * `OkHttpDataSource`, and the app's Coil loader — against the phone's own cast file server on loopback (real
 * `HomeNetworks` rule) and against the CI PC (PC-B's outbox photo, 2.2 `ferry.py`). Any real client that sends
 * `Origin` (or a non-number Host) would fail here; then the rule is narrowed, not the client changed.
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class RealClientsTest {
    private val ctx get() = Probe.context

    private fun okHttp(url: String): Int =
        AppGraph.httpClient().newCall(Request.Builder().url(url).build()).execute().use { r -> r.body?.bytes(); r.code }

    /** Opens [url] with [ds] and reads it to the end; an HTTP error status throws (InvalidResponseCodeException). */
    private fun read(ds: DataSource, url: String): Long {
        try {
            ds.open(DataSpec(Uri.parse(url)))
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = ds.read(buf, 0, buf.size)
                if (n < 0) break
                total += n
            }
            return total
        } finally {
            ds.close()
        }
    }

    private fun coil(url: String, f: OutFile): Boolean = runBlocking {
        val r = TvThumbnails.loader(ctx).execute(TvThumbnails.request(ctx, url, f))
        Probe.record("real_clients_coil", "$url -> ${r.javaClass.simpleName}")
        r is SuccessResult
    }

    @Test
    fun clientsReachThePhoneServer() {
        ServerSafetyHelpers.withFileServer { srv ->
            val url = srv.urlFor(0, "127.0.0.1")
            val size = ServerSafetyHelpers.jpeg.size.toLong()
            assertEquals(200, okHttp(url))
            assertEquals(size, read(DefaultHttpDataSource.Factory().createDataSource(), url))
            assertEquals(size, read(OkHttpDataSource.Factory(AppGraph.httpClient()).createDataSource(), url))
            assertTrue("Coil", coil(url, OutFile(0, "photo.jpg", size, 1L, "image", url)))
        }
    }

    @Test
    fun clientsReachTheCiPc() {
        val base = "http://${SendHelpers.pcB}"
        assertEquals(200, okHttp("$base/api/v1/info"))
        val list = AppGraph.httpClient().newCall(Request.Builder().url("$base/api/v1/outbox").build()).execute().use { r ->
            assertEquals(200, r.code)
            FerryJson.decodeFromString(OutboxList.serializer(), r.body!!.string())
        }
        val photo = list.files.first { it.name.endsWith(".jpg") }
        val url = if (photo.url.startsWith("http")) photo.url else base + "/" + photo.url.trimStart('/')
        Probe.record("real_clients_pc", "photo=${photo.name} url=$url")
        assertEquals(photo.size, read(DefaultHttpDataSource.Factory().createDataSource(), url))
        assertEquals(photo.size, read(OkHttpDataSource.Factory(AppGraph.httpClient()).createDataSource(), url))
        assertTrue("Coil", coil(url, photo))
    }
}
