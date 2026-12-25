package app.ferry.core.fs

import app.ferry.core.HostPort
import app.ferry.core.SystemClock
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.Devices
import app.ferry.core.http.MiniHttpConfig
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.http.StreamLimits
import app.ferry.core.itemOf
import app.ferry.core.model.Peer
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryClient
import app.ferry.core.net.FerryException
import app.ferry.core.net.FerryHttp
import app.ferry.core.upload.EngineConfig
import app.ferry.core.upload.EngineState
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.Summary
import app.ferry.core.upload.UploadEngine
import app.ferry.core.upload.UploadTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * 2.3 Ph45 (rule 0, design §1.7, §2.5): the sending side of a phone (`Devices`, `UploadEngine`, `FerryClient`) against the
 * receiving side of another one (`FsRoutes`), over loopback. Only the places behind them are in memory.
 */
class EngineAgainstFsServerTest {
    private val a = "aaaaaaaaaaaaaaaa"
    private val b = "bbbbbbbbbbbbbbbb"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val servers = mutableListOf<MiniHttpServer>()
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    /** What a broadcast would find now. */
    private val heard: MutableList<Peer> = Collections.synchronizedList(mutableListOf())
    private val quick = EngineConfig(probeEveryMs = 100, rediscoverEveryMs = 300, busyRetryMs = 50, progressEveryMs = 20)

    private val devices = Devices({ heard.toList() }, { hp, to -> FerryClient(FerryHttp.newClient(null, "Test phone"), hp, to = to) },
        { "0000000000000000" })

    @After fun tearDown() {
        scope.cancel()
        servers.forEach { it.close() }
    }

    private fun start(m: FsMemory, port: Int = 0, limits: StreamLimits = StreamLimits()): Int {
        val until = System.currentTimeMillis() + 10_000
        while (true) {
            val s = MiniHttpServer(port, MiniHttpConfig(maxConnections = 40, stream = limits))
            m.routes.install(s)
            try {
                return s.start().also { servers += s }
            } catch (e: java.io.IOException) { // the port of the one before is not free yet
                s.close()
                if (System.currentTimeMillis() > until) throw e
                Thread.sleep(100)
            }
        }
    }

    private fun peer(m: FsMemory, port: Int) = Peer(m.info.name, m.info.deviceType, "127.0.0.1", port, m.info.version, 2, m.id)

    private fun engine(id: String, limitMs: Long = 60_000, config: EngineConfig = quick): UploadEngine {
        val target = UploadTarget(DeviceKey(id, "Mia's phone"), "phone", limitMs, false)
        return UploadEngine(scope, { null as FerryApi? }, { devices.find(target.key)?.api }, SystemClock, config,
            log = { println("[engine ${System.currentTimeMillis() % 100_000}] $it") }, target = target,
            event = { n, kv -> events += n + kv.joinToString("") { " ${it.first}=${it.second}" } })
    }

    private fun files(n: Int, seed: Int = 1) = (1..n).associate { "IMG_%03d.jpg".format(it) to Random(seed * 1000 + it).nextBytes(20_000 + it * 777) }

    private fun UploadEngine.send(files: Map<String, ByteArray>) = add(files.map { (n, x) -> itemOf(x, n, 1_650_000_000_000L) })

    private fun finish(e: UploadEngine, seconds: Long = 60): Summary = runBlocking { withTimeout(seconds * 1000) { e.awaitFinished() } }

    private fun await(e: UploadEngine, what: (EngineState) -> Boolean) = runBlocking { withTimeout(30_000) { e.state.first(what) } }

    private fun assertArrived(files: Map<String, ByteArray>, m: FsMemory) {
        assertEquals(files.keys.sorted(), m.inbox.files.keys.sorted())
        for ((n, x) in files) assertArrayEquals(n, x, m.inbox.files[n])
    }

    @Test fun normal() {
        val m = FsMemory(a)
        heard += peer(m, start(m))
        val e = engine(a)
        val f = files(30)
        e.send(f)
        val s = finish(e)
        assertEquals(30, s.saved)
        assertNull(s.stop)
        assertArrived(f, m)
        assertEquals("the uploads of one run may come two at a time", 2, m.inbox.most.get())
        assertTrue(e.state.value.items.all { (it.status as ItemStatus.Saved).verified })
        assertEquals("Mia's phone", e.state.value.pcName)
        // once more: everything is there already
        val again = engine(a)
        again.send(f)
        assertEquals(30, finish(again).alreadyOnPc)
        assertArrived(f, m)
    }

    @Test fun busyIsNoFailure() {
        val m = FsMemory(a)
        heard += peer(m, start(m, limits = StreamLimits(perAddress = 1, total = 1)))
        m.inbox.onWrite = { Thread.sleep(3) }
        val e = engine(a)
        val f = files(12)
        e.send(f)
        val s = finish(e)
        assertEquals(12, s.saved)
        assertEquals(0, s.failed)
        assertArrived(f, m)
    }

    @Test fun closedInTheMiddleAndOpenedAgain() {
        val m = FsMemory(a)
        heard += peer(m, start(m))
        m.inbox.onCommit = { if (m.inbox.files.size == 5) m.open = false }
        val e = engine(a)
        val f = files(20)
        e.send(f)
        await(e) { it.phase == Phase.WaitingForPc }
        Thread.sleep(500)
        assertTrue("${m.inbox.files.size}", m.inbox.files.size in 6..8) // what was running may finish
        assertTrue("device event=gone id=aaaa type=phone in_use=yes" in events)
        m.inbox.onCommit = {}
        m.open = true
        assertEquals(20, finish(e).saved)
        assertArrived(f, m)
    }

    @Test fun closedForGood() {
        val m = FsMemory(a)
        heard += peer(m, start(m))
        m.inbox.onCommit = { if (m.inbox.files.size == 3) m.open = false }
        val e = engine(a, limitMs = 1_500)
        e.send(files(20))
        val s = finish(e)
        assertEquals(StopReason.Closed, s.stop)
        assertEquals(m.inbox.files.size, s.saved)
        assertEquals(20, s.saved + s.notSent)
    }

    @Test fun lostForLongerThanTheLimitThenRetry() {
        val m = FsMemory(a)
        val port = start(m)
        heard += peer(m, port)
        val gone = AtomicInteger()
        m.inbox.onCommit = { if (m.inbox.files.size == 4 && gone.getAndIncrement() == 0) Thread { servers[0].close() }.start() }
        val e = engine(a, limitMs = 1_500)
        val f = files(20)
        e.send(f)
        val s = finish(e)
        assertEquals(StopReason.PcNotFound, s.stop)
        assertEquals("nothing waits for later", 0, e.handedOverItems().size)
        assertEquals(20, s.saved + s.notSent + s.alreadyOnPc)
        start(m, port)
        e.retry()
        finish(e)
        assertArrived(f, m)
    }

    /** Rule 0, clause 2. */
    @Test fun anotherDeviceAtTheOldAddressGetsNothing() {
        val mine = FsMemory(a)
        val port = start(mine)
        heard += peer(mine, port)
        mine.inbox.onCommit = { if (mine.inbox.files.size == 4) Thread { servers[0].close() }.start() }
        val e = engine(a)
        val f = files(20)
        e.send(f)
        await(e) { it.phase == Phase.WaitingForPc }
        // the same address and the same name, another phone; discovery still tells the old story
        val other = FsMemory(b)
        start(other, port)
        Thread.sleep(1_500)
        assertEquals("not one request with a file", 0, other.inbox.seen.size)
        assertTrue("it was asked who it is", app.ferry.core.fs.Work.Info in other.asked)
        assertTrue("device event=wrong_device id=aaaa type=phone" in events)
        // the right one is back somewhere else
        mine.inbox.onCommit = {}
        val moved = start(mine)
        heard.clear()
        heard += peer(other, port)
        heard += peer(mine, moved)
        finish(e)
        assertArrived(f, mine)
        assertEquals(0, other.inbox.files.size + other.inbox.seen.size)
    }

    /** The second guard alone: a client made for one phone, and another phone at its address. */
    @Test fun theHeaderAloneStopsIt() {
        val other = FsMemory(b)
        val port = start(other)
        val c = FerryClient(FerryHttp.newClient(null, "Test phone"), HostPort("127.0.0.1", port), to = a)
        runBlocking {
            c.info()
            val item = itemOf(Random(1).nextBytes(3_000_000), "a.jpg")
            try {
                c.upload(item, item.source.open()) { }
                fail("taken")
            } catch (e: FerryException.WrongDevice) {
                assertEquals(0, other.inbox.begun.get())
            }
        }
    }

    @Test fun whatTheClientMakesOfTheAnswers() {
        val m = FsMemory(a)
        val c = FerryClient(FerryHttp.newClient(null, "Test phone"), HostPort("127.0.0.1", start(m)), to = a)
        val item = itemOf(Random(1).nextBytes(3_000), "a.jpg")
        fun upload() = runBlocking { c.upload(item, item.source.open()) { } }
        m.source.files[listOf("Docs", "a.txt")] = "hello".toByteArray()
        runBlocking {
            c.info()
            val docs = c.fsList(FsLoc("files")).entries.single()
            val file = FsLoc("files").child(docs).child(c.fsList(FsLoc("files").child(docs)).entries.single())
            val h = c.fsHash(file, 30_000)!!
            m.source.files[listOf("Docs", "a.txt")] = "HELLO".toByteArray() // same size and date: only `fresh` sees it
            assertEquals(h.sha256, c.fsHash(file, 30_000)!!.sha256)
            assertTrue(h.sha256 != c.fsHash(file, 30_000, fresh = true)!!.sha256)
        }
        m.inbox.refuse = FsRefused(403, "no_access")
        try { upload(); fail() } catch (e: FerryException.NoAccess) { }
        m.inbox.refuse = FsRefused(507, "disk_full")
        try { upload(); fail() } catch (e: FerryException.DiskFull) { }
        m.inbox.refuse = null
        m.open = false
        try { upload(); fail() } catch (e: FerryException.Closed) { }
        m.open = true
        assertEquals(true, upload().dateKept == false) // this item has no date
    }
}
