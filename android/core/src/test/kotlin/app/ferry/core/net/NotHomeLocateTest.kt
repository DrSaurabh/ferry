package app.ferry.core.net

import app.ferry.core.HostPort
import app.ferry.core.discovery.LocateResult
import app.ferry.core.discovery.PcLocator
import app.ferry.core.discovery.PcStore
import app.ferry.core.http.MiniHttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M232 (plan Ph23, phone side of Ph21a/b's refusal): a PC that answers `403 {"reason":"not_home_network"}` is
 * [LocateResult.NotHome] at once (the phone says "<PC> answered, but this phone is on a different network"), not
 * "not found" after 10 s. A real refusing server (the Kotlin M246 writer) on loopback.
 */
class NotHomeLocateTest {
    private class Store(override var lastKnown: HostPort?, override var manual: HostPort? = null, override var chosenName: String? = null) : PcStore

    private fun refusing() = MiniHttpServer(0, peerFilter = { Refusal.NotHome }).also { s ->
        s.route("GET", "/api/v1/info") { _, res -> res.json(200, """{"app":"ferry","protocol":2,"version":"2.2.0","name":"PC"}""") }
    }

    private fun client(hp: HostPort) = FerryClient(FerryHttp.newClient(null, "JVM test"), hp)

    @Test
    fun clientMapsTheRefusal(): Unit = runBlocking {
        refusing().use { s ->
            val hp = HostPort("127.0.0.1", s.start())
            val e = runCatching { client(hp).info(3_000) }.exceptionOrNull()
            assertTrue("got $e", e is FerryException.NotHome)
        }
    }

    @Test
    fun locateSaysNotHomeNotNotFound(): Unit = runBlocking {
        refusing().use { s ->
            val hp = HostPort("127.0.0.1", s.start())
            val store = Store(lastKnown = hp)
            val r = PcLocator({ client(it) }, discovery = null, store = store).locate()
            assertEquals(LocateResult.NotHome(hp), r)
            assertEquals("nothing forgotten or stored", hp, store.lastKnown)
        }
    }
}
