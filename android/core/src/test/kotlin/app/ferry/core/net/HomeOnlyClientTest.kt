package app.ferry.core.net

import app.ferry.core.discovery.DiscoveryClient
import app.ferry.core.discovery.DiscoveryCodec
import app.ferry.core.discovery.DiscoveryReply
import app.ferry.core.discovery.FakeUdp
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

/** Rule 0, clause 8 (code audit CO306): the app's own calls go to a device of the home or nowhere. */
class HomeOnlyClientTest {
    private val http = FerryHttp.newClient(null, "JVM test")

    @Test fun aRedirectIsNeverFollowed() {
        val elsewhere = AtomicInteger()
        val b = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> elsewhere.incrementAndGet(); x.sendResponseHeaders(200, -1); x.close() }; start() }
        val a = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        a.createContext("/") { x ->
            x.requestBody.readBytes()
            x.responseHeaders.add("Location", "http://127.0.0.1:${b.address.port}/taken")
            x.sendResponseHeaders(x.requestURI.path.drop(1).toInt(), -1)
            x.close()
        }
        a.start()
        try {
            for (code in listOf(301, 302, 303, 307, 308)) {
                val url = "http://127.0.0.1:${a.address.port}/$code"
                for (r in listOf(Request.Builder().url(url), Request.Builder().url(url).post("a photo".toRequestBody())))
                    http.newCall(r.build()).execute().use { assertEquals(code, it.code) }
            }
            assertEquals(0, elsewhere.get())
        } finally {
            a.stop(0)
            b.stop(0)
        }
    }

    @Test fun onlyPrivateAddressesAreCalled() {
        for (ok in listOf("127.0.0.1", "10.0.2.2", "172.16.0.9", "192.168.1.20")) assertTrue(ok, HomePeerRule.mayCall(InetAddress.getByName(ok)))
        for (no in listOf("8.8.8.8", "192.0.2.1", "172.32.0.1", "169.254.1.1", "100.64.0.1", "0.0.0.0", "2001:db8::1", "fe80::1")) {
            assertFalse(no, HomePeerRule.mayCall(InetAddress.getByName(no)))
            val host = if (':' in no) "[$no]" else no
            try {
                http.newCall(Request.Builder().url("http://$host:8765/api/v1/info").build()).execute().close()
                fail("$no was called")
            } catch (e: UnknownHostException) {
                assertEquals("refused before it is tried: $no", "not an address of a home network", e.message)
            }
        }
    }

    @Test fun anAnswerFromOutsideIsNoDevice(): Unit = runBlocking {
        val udp = { FakeUdp { data, _, _ ->
            val ask = DiscoveryCodec.parseRequest(data, data.size)!!
            for ((name, from) in listOf("Foreign" to "192.0.2.7", "Home PC" to "192.168.1.20"))
                deliver(DiscoveryCodec.reply(DiscoveryReply(name = name, deviceType = "pc", port = 8765, version = "2.3.1", nonce = ask.nonce)), InetAddress.getByName(from))
        } }
        val found = DiscoveryClient(udp, { listOf(InetAddress.getByName("255.255.255.255")) }, "phone" to "phone").discover(sends = 1, gapMs = 10, listenMs = 300)
        assertEquals(listOf("Home PC"), found.map { it.name })
    }
}
