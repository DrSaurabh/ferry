package app.ferry.core.it

import app.ferry.core.BytesSource
import app.ferry.core.SystemClock
import app.ferry.core.net.FerryClient
import app.ferry.core.net.FerryHttp
import app.ferry.core.sha256
import app.ferry.core.upload.EngineConfig
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.UploadEngine
import app.ferry.core.upload.UploadItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** 2.2 S2 (M209) end to end with the real ferry.py: trailer verified; `--test-flip-hash=1|2` → retry_ok | failed. */
class IntegrityAgainstFerryPyTest {
    private val pcs = mutableListOf<FerryPcProcess>()
    private val scopes = mutableListOf<CoroutineScope>()
    private val ids = AtomicLong()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        pcs.forEach { it.close() }
    }

    private fun run(flip: Int?, bytes: ByteArray, name: String): Pair<ItemStatus, List<String>> = runBlocking {
        val pc = FerryPcProcess.start(flipHash = flip).also { pcs += it }
        val client = FerryClient(FerryHttp.newClient(null, "JVM integrity test"), pc.base)
        val events = Collections.synchronizedList(mutableListOf<String>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val engine = UploadEngine(scope, { client }, { null }, SystemClock, EngineConfig(), log = { println("[engine] $it") },
            event = { n, kv -> events += n + " " + kv.joinToString(" ") { "${it.first}=${it.second}" } }, target = app.ferry.core.ANY_PC)
        engine.add(listOf(UploadItem(ids.incrementAndGet(), BytesSource(bytes, name), name, bytes.size.toLong(), 1_600_000_000_000L)))
        withTimeout(60_000) { engine.awaitFinished() }
        engine.state.value.items.single().status to events.toList()
    }

    @Test
    fun verifiedAndByteIdentical() {
        val bytes = Random(21).nextBytes(3 * 1024 * 1024 + 5)
        val (st, events) = run(null, bytes, "IMG_21.jpg")
        assertTrue("$st", st is ItemStatus.Saved)
        assertEquals(listOf("verify dir=up result=ok size=${bytes.size}"), events)
        assertEquals(sha256(bytes), sha256(File(pcs[0].inbox, "IMG_21.jpg").readBytes()))
        assertTrue(pcs[0].awaitLogUpTo().any { "saved IMG_21.jpg" in it && "· verified · from" in it })
    }

    @Test
    fun oneFlipIsRetriedOk() {
        val bytes = Random(22).nextBytes(200_000)
        val (st, events) = run(1, bytes, "IMG_22.jpg")
        assertTrue("$st", st is ItemStatus.Saved)
        assertEquals("verify dir=up result=retry_ok size=200000", events.last())
        assertEquals(listOf("IMG_22.jpg"), pcs[0].inbox.list()!!.filter { !it.startsWith(".") }.sorted())
    }

    @Test
    fun twoFlipsFailAndNothingIsKept() {
        val bytes = Random(23).nextBytes(200_000)
        val (st, events) = run(2, bytes, "IMG_23.jpg")
        assertEquals(ItemStatus.Failed(FailReason.NotIntact), st)
        assertEquals(2, events.count { it.startsWith("verify dir=up result=mismatch") })
        assertTrue(events.last().startsWith("verify dir=up result=failed"))
        assertEquals(emptyList<String>(), pcs[0].inbox.list()!!.toList())
    }
}
