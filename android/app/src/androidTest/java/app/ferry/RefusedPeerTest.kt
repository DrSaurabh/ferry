package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.http.RefusalAnswer
import app.ferry.probe.Probe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.net.ConnectException

/**
 * Phone suite (Ph21b; S1, M203, M232, M246; plan CP207/CP223): with the debug switch `TREAT_LOOPBACK_AS_FOREIGN`
 * the phone's cast file server (real `HomeNetworks` rule) refuses 127.0.0.1 like a foreign peer: a client that
 * POSTs a body before reading still reads `403 {"reason":"not_home_network"}`; a browser navigation gets the page;
 * the `refused … server=cast` line is written once (rate limit). Without the switch, `[::1]` is refused `ipv6`
 * (M203a), and a web page's request (`Origin`) is refused `origin` (M202).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING) // one `refused` line per address and reason in an hour, whatever server: the cast server's test looks at it first
class RefusedPeerTest {
    @After fun tearDown() {
        AppGraph.homeNetworks.treatLoopbackAsForeign = false
    }

    @Test
    fun loopbackTreatedAsForeignIsRefusedWithABody() {
        AppGraph.homeNetworks.treatLoopbackAsForeign = true
        ServerSafetyHelpers.withFileServer { srv ->
            val port = srv.urlFor(0, "127.0.0.1").substringAfter("127.0.0.1:").substringBefore('/').toInt()
            val post = ServerSafetyHelpers.raw(
                "127.0.0.1", port,
                "POST /c/x/0 HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nContent-Type: application/json\r\nContent-Length: 6000\r\n\r\n",
                ByteArray(6000) { 'a'.code.toByte() },
            )
            Probe.record("refused_post", "code=${post.code} body=${post.body}")
            assertEquals(403, post.code)
            assertEquals("""{"reason":"not_home_network"}""", post.body)
            val page = ServerSafetyHelpers.raw("127.0.0.1", port, "GET / HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAccept: text/html\r\n\r\n")
            assertEquals(403, page.code)
            assertTrue(page.body, page.body.contains(RefusalAnswer.HOME_ONLY_TEXT))
        }
        val lines = AppGraph.ringLog.snapshot().filter { it.contains("refused") && it.contains("server=cast") && it.contains("peer=127.0.0.1") }
        Probe.record("refused_lines", lines)
        assertEquals("one rate-limited line: $lines", 1, lines.size)
        assertTrue(lines[0], lines[0].contains("reason=not_home_network"))
    }

    /** 2.3 Ph47 (rule 0, clause 8): the server other devices use, in the running app. */
    @Test
    fun thePhonesOwnServerRefusesStrangers() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        ShareClient.launch().use {
            AppGraph.homeNetworks.treatLoopbackAsForeign = true
            for (path in listOf("info", "fs/roots", "fs/list?root=photos&p=all")) {
                val a = ServerSafetyHelpers.raw("127.0.0.1", 8766, "GET /api/v1/$path HTTP/1.1\r\nHost: 127.0.0.1:8766\r\n\r\n")
                assertEquals(path, 403, a.code)
                assertEquals("""{"reason":"not_home_network"}""", a.body)
            }
            val sent = ServerSafetyHelpers.raw("127.0.0.1", 8766, "POST /api/v1/upload?name=stranger.jpg&size=6000 HTTP/1.1\r\nHost: 127.0.0.1:8766\r\n" +
                "X-Ferry-Sha256: trailer\r\nContent-Length: 6064\r\n\r\n", ByteArray(6064))
            assertEquals(403, sent.code)
            assertTrue(AppGraph.share.notices.value.isEmpty())
            AppGraph.homeNetworks.treatLoopbackAsForeign = false
            val page = ServerSafetyHelpers.raw("127.0.0.1", 8766, "GET /api/v1/fs/roots HTTP/1.1\r\nHost: 127.0.0.1:8766\r\nOrigin: http://evil.example\r\n\r\n")
            assertEquals("a web page", 403, page.code)
            assertEquals(200, ShareClient.get("fs/roots").code)
        }
        ShareClient.waitOff()
    }

    /** 2.3 Ph53 (rule 0, clause 8): the TV's new routes, on the receiver's server. */
    @Test
    fun theTvsNewRoutesRefuseStrangers() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val dir = app.ferry.core.cast.ReceivedFiles.dir(Probe.context.filesDir)
        dir.deleteRecursively()
        CastHelpers.launchLoopback().use {
            SendHelpers.waitUntil("the TV answers", 15_000) { app.ferry.ui.tv.CastReceiverHost.listening }
            AppGraph.homeNetworks.treatLoopbackAsForeign = true
            for (path in listOf("info", "fs/roots", "fs/list?root=received", "fs/file?root=received&p=a.jpg")) {
                val a = ServerSafetyHelpers.raw("127.0.0.1", 8766, "GET /api/v1/$path HTTP/1.1\r\nHost: 127.0.0.1:8766\r\n\r\n")
                assertEquals(path, 403, a.code)
            }
            val sent = ServerSafetyHelpers.raw("127.0.0.1", 8766, "POST /api/v1/upload?name=stranger.jpg&size=6000 HTTP/1.1\r\nHost: 127.0.0.1:8766\r\n" +
                "X-Ferry-Sha256: trailer\r\nContent-Length: 6064\r\n\r\n", ByteArray(6064))
            assertEquals(403, sent.code)
            assertTrue("nothing kept", dir.list().isNullOrEmpty())
            AppGraph.homeNetworks.treatLoopbackAsForeign = false
            val page = ServerSafetyHelpers.raw("127.0.0.1", 8766, "GET /api/v1/fs/roots HTTP/1.1\r\nHost: 127.0.0.1:8766\r\nOrigin: http://evil.example\r\n\r\n")
            assertEquals("a web page", 403, page.code)
            assertEquals(200, ShareClient.get("fs/roots").code)
        }
    }

    @Test
    fun ipv6LoopbackIsRefused() {
        ServerSafetyHelpers.withFileServer { srv ->
            val port = srv.urlFor(0, "127.0.0.1").substringAfter("127.0.0.1:").substringBefore('/').toInt()
            val answer = try {
                ServerSafetyHelpers.raw("::1", port, "GET /c/x/0 HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n")
            } catch (e: ConnectException) {
                null // bound to IPv4 only on this image: [::1] can't even connect
            }
            Probe.record("refused_ipv6", answer?.let { "code=${it.code} body=${it.body}" } ?: "no connection")
            if (answer != null) {
                assertEquals(403, answer.code)
                assertEquals("""{"reason":"ipv6"}""", answer.body)
            }
            // and the IPv4 loopback is still answered (CP206)
            val ok = ServerSafetyHelpers.raw("127.0.0.1", port, "GET ${srv.urlFor(0, "127.0.0.1").substringAfter(":$port")} HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n")
            assertEquals(200, ok.code)
        }
    }

    @Test
    fun webPageRequestsAreRefused() {
        ServerSafetyHelpers.withFileServer { srv ->
            val url = srv.urlFor(0, "127.0.0.1")
            val port = url.substringAfter("127.0.0.1:").substringBefore('/').toInt()
            val path = url.substringAfter(":$port")
            val origin = ServerSafetyHelpers.raw("127.0.0.1", port, "GET $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nOrigin: http://evil.example\r\n\r\n")
            assertEquals(403, origin.code)
            assertEquals("""{"reason":"origin"}""", origin.body)
            val host = ServerSafetyHelpers.raw("127.0.0.1", port, "GET $path HTTP/1.1\r\nHost: evil.example\r\n\r\n")
            assertEquals(403, host.code)
            assertTrue(host.body, host.body.contains(RefusalAnswer.HOME_ONLY_TEXT))
        }
    }
}
