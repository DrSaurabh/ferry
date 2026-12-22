package app.ferry.core.setup

import app.ferry.core.net.FerryHttp
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/** Ph32 (M1, M225, M202; plan §1 rows M1/M225): the phone's setup server serves exactly its four paths. */
class SetupServerRoutesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val servers = mutableListOf<SetupServer>()
    private val http = FerryHttp.newClient(null, "Test phone").newBuilder().followRedirects(false).build()
    private val served = mutableListOf<String>()

    /** onServed runs on the server thread after the answer was written: the client may read it first (B390). */
    private fun waitServed(vararg want: String) {
        val until = System.currentTimeMillis() + 5_000
        fun ok() = synchronized(served) { served.containsAll(want.toList()) }
        while (!ok() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue(synchronized(served) { "$served" }, ok())
    }

    @After
    fun tearDown() = servers.forEach { it.close() }

    private fun start(apk: java.io.File?, zip: java.io.File?): Int {
        val s = SetupServer(apk, zip, port = 0, onServed = { p, r -> synchronized(served) { served += "$p $r" } })
        servers += s
        return s.start()
    }

    private fun <T> get(port: Int, path: String, vararg headers: Pair<String, String>, read: (Response) -> T): T {
        val b = Request.Builder().url("http://127.0.0.1:$port$path")
        headers.forEach { b.header(it.first, it.second) }
        return http.newCall(b.build()).execute().use(read)
    }

    private fun file(name: String, bytes: ByteArray) = tmp.newFile(name).apply { writeBytes(bytes) }

    @Test
    fun servesPageApkRedirectAndZip() {
        val apkBytes = Random(3).nextBytes(150_000)
        val zipBytes = Random(4).nextBytes(90_000)
        val port = start(file("base.apk", apkBytes), file("Ferry-PC.zip", zipBytes))
        get(port, "/") { r ->
            assertEquals(200, r.code)
            assertTrue(r.header("Content-Type")!!.startsWith("text/html"))
            val page = r.body!!.string()
            assertTrue(page.contains("href=\"/Ferry-PC.zip\""))
            assertTrue(page.contains("href=\"/Ferry.apk\""))
            assertFalse("no checksum text (M225)", page.contains("SHA", ignoreCase = true))
        }
        get(port, "/tv") { r ->
            assertEquals(302, r.code)
            assertEquals("/Ferry.apk", r.header("Location"))
        }
        get(port, "/Ferry.apk") { r ->
            assertEquals(200, r.code)
            assertEquals("application/vnd.android.package-archive", r.header("Content-Type"))
            assertArrayEquals(apkBytes, r.body!!.bytes())
        }
        get(port, "/Ferry.apk", "Range" to "bytes=100-199") { r ->
            assertEquals(206, r.code)
            assertArrayEquals(apkBytes.copyOfRange(100, 200), r.body!!.bytes())
        }
        get(port, "/Ferry-PC.zip") { r ->
            assertEquals(200, r.code)
            assertEquals("application/zip", r.header("Content-Type"))
            assertArrayEquals(zipBytes, r.body!!.bytes())
        }
        waitServed("/ page", "/tv redirect", "/Ferry.apk ok", "/Ferry-PC.zip ok")
    }

    @Test
    fun nothingElseIsServed() {
        val port = start(file("base.apk", ByteArray(10)), null)
        for (p in listOf("/x", "/Ferry.apk/", "/tv/", "/../base.apk", "/c/0/0", "/api/v1/info", "/Ferry-PC.zip")) {
            get(port, p) { r -> assertEquals(p, 404, r.code) }
        }
    }

    @Test
    fun splitInstallServesNoApk() {
        val port = start(null, null)
        get(port, "/") { r ->
            val page = r.body!!.string()
            assertFalse(page.contains("href=\"/Ferry.apk\""))
            assertFalse(page.contains("href=\"/Ferry-PC.zip\""))
            assertTrue(page.contains(SetupPage.NO_APK.substring(0, 20)))
        }
        get(port, "/Ferry.apk") { r -> assertEquals(404, r.code) }
        get(port, "/tv") { r -> assertEquals(302, r.code) } // the redirect target then answers 404
        waitServed("/Ferry.apk split")
    }

    @Test
    fun foreignHostAndOriginAreRefused() {
        val port = start(file("base.apk", ByteArray(10)), null)
        java.net.Socket("127.0.0.1", port).use { so ->
            so.getOutputStream().write("GET /Ferry.apk HTTP/1.1\r\nHost: evil.example:$port\r\n\r\n".toByteArray())
            val head = so.getInputStream().bufferedReader().readLine()
            assertTrue(head, head.startsWith("HTTP/1.1 403"))
        }
        get(port, "/Ferry.apk", "Origin" to "http://evil.example") { r -> assertEquals(403, r.code) }
    }

    @Test
    fun keptZipIsServedOnlyWhileItsHashMatches() {
        val dir = tmp.newFolder("setup")
        val store = PcZipStore(dir)
        assertEquals(null, store.servable())
        val bytes = Random(5).nextBytes(5_000)
        store.zip.writeBytes(bytes)
        assertEquals(null, store.servable()) // no recorded hash → not served
        store.remember(PcZipStore.sha256(store.zip))
        assertEquals(store.zip, store.servable())
        bytes[10] = (bytes[10] + 1).toByte()
        store.zip.writeBytes(bytes)
        assertEquals(null, store.servable()) // changed since it was received (M225)
    }
}
