package app.ferry.core.download

import app.ferry.core.Clock
import app.ferry.core.device.DeviceKey
import app.ferry.core.model.OutFile
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import kotlin.random.Random

/** `DownloadQueue` against [FakeDownloadApi] in virtual time (plan §3.7, design §4.5). */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadQueueTest {
    private class Env(scope: TestScope, rediscover: suspend () -> FerryApi? = { null }) {
        val clock = Clock { scope.testScheduler.currentTime }
        val bytes = HashMap<String, ByteArray>()
        val fake = FakeDownloadApi { url -> bytes.getValue(url) }
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val sinks = mutableListOf<RecordingSink>()
        val rediscoverTimes = mutableListOf<Long>()
        var waitedForPc = false
        val queue = DownloadQueue(
            scope.backgroundScope,
            { fake },
            {
                rediscoverTimes += clock.nowMs()
                rediscover()
            },
            clock,
            log = { println("[${clock.nowMs()}] $it") },
        )

        init {
            scope.backgroundScope.launch { queue.waitingForPc.collect { if (it) waitedForPc = true } }
        }

        fun file(id: Int, name: String, size: Int = 300_000): OutFile {
            val url = "/api/v1/outbox/$id/$name"
            bytes[url] = Random(id).nextBytes(size)
            return OutFile(id, name, size.toLong(), url = url)
        }

        val factory: (OutFile) -> DownloadSink = { f ->
            val n = sinks.count { it.label.startsWith(f.name + "#") } + 1
            RecordingSink("${f.name}#$n", events).also { sinks += it }
        }

        fun sinksOf(name: String) = sinks.filter { it.label.startsWith("$name#") }

        suspend fun await(id: Int, cond: (DownloadStatus?) -> Boolean): DownloadStatus? =
            queue.state.first { cond(it[id]) }[id]

        suspend fun awaitEnd(id: Int): DownloadStatus? = await(id) {
            it is DownloadStatus.Done || it is DownloadStatus.Failed || it is DownloadStatus.Cancelled
        }

        /** [PB17] for every sink: close before commit/abort, never both, never commit on an open stream. */
        fun assertContract() {
            for (s in sinks) {
                assertFalse("${s.label} commit while open", s.commitWhileOpen)
                assertFalse("${s.label} abort while open", s.abortWhileOpen)
                assertFalse("${s.label} committed and aborted", s.committed && s.aborted)
            }
        }
    }

    @Test
    fun oneAtATimeInOrder() = runTest {
        val env = Env(this)
        val files = (1..3).map { env.file(it, "f$it.jpg") }
        for (f in files) env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        for (f in files) {
            val st = env.awaitEnd(f.id)
            assertEquals(DownloadStatus.Done("saved-${f.name}#1", "uri-${f.name}#1"), st)
            assertArrayEquals(env.bytes.getValue(f.url), env.sinksOf(f.name).single().data.toByteArray())
        }
        assertEquals(1, env.fake.maxActive)
        assertEquals(files.map { it.url }, env.fake.started)
        assertEquals(listOf("f1.jpg#1:open", "f1.jpg#1:close", "f1.jpg#1:commit"), env.events.filter { it.startsWith("f1.jpg") })
        env.assertContract()
    }

    /** Ph27a (design §4.2, S2): a PC-explorer file is checked with `fs/hash` of its location, not the outbox's. */
    @Test
    fun fsSourceIsCheckedWithFsHash() = runTest {
        val env = Env(this)
        val f = env.file(7, "Beach 1.jpg")
        val loc = app.ferry.core.fs.FsLoc("T", listOf("Photos", "Beach 1.jpg"))
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(env.bytes.getValue(f.url))
            .joinToString("") { "%02x".format(it) }
        env.fake.fsHash = { HashAnswer(digest, f.size, 0) }
        env.queue.enqueue(f, DownloadQueue.Source.Fs(FAKE_PC, loc), env.factory)
        assertEquals(DownloadStatus.Done("saved-Beach 1.jpg#1", "uri-Beach 1.jpg#1"), env.awaitEnd(7))
        assertEquals(listOf(loc), env.fake.fsHashAsked.toList())
        assertEquals(0, env.fake.hashCalls.get())

        // M209(2): the PC's file is now another size → "changed on the PC", nothing kept.
        val g = env.file(8, "clip.mp4")
        env.fake.fsHash = { HashAnswer("0".repeat(64), g.size + 1, 0) }
        env.queue.enqueue(g, DownloadQueue.Source.Fs(FAKE_PC, loc.parent()!!.child("clip.mp4")), env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.CHANGED_ON_PC), env.awaitEnd(8))
        assertTrue(env.sinksOf("clip.mp4").all { it.aborted && !it.committed })
        env.assertContract()
    }

    /** CS301: every PC numbers its outbox from 1; the row has its own id, the PC is asked for its own number. */
    @Test
    fun aRowIsNotTheNumberInTheOutbox() = runTest {
        val env = Env(this)
        val asked = Collections.synchronizedList(mutableListOf<Int>())
        val f = env.file(1, "a.jpg")
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(env.bytes.getValue(f.url)).joinToString("") { "%02x".format(it) }
        env.fake.hash = { id -> asked += id; HashAnswer(digest, f.size, 0) }
        env.queue.enqueue(f.copy(id = 7001), DownloadQueue.Source.Outbox(FAKE_PC, 1), env.factory)
        assertTrue(env.awaitEnd(7001) is DownloadStatus.Done)
        assertEquals(listOf(1), asked)
        assertEquals("the same number of another PC has no status", null, env.queue.state.value[1])
    }

    /** CO311: the name of a phone's or TV's file stands in no log line, whatever happens to it. */
    @Test
    fun filesOfOtherDevicesAreNotNamedInTheLog() = runTest {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        val fake = FakeDownloadApi { Random(1).nextBytes(100_000) }
        val queue = DownloadQueue(backgroundScope, { fake }, { null }, Clock { testScheduler.currentTime }, log = { lines += it },
            event = { n, kv -> lines += n + kv.joinToString { " ${it.first}=${it.second}" } })
        val loc = app.ferry.core.fs.FsLoc("downloads", listOf("secret.pdf"))
        val f = OutFile(9, "secret.pdf", 100_000, url = "/api/v1/fs/file?p=x")
        fun save(id: Int) = queue.enqueue(f.copy(id = id), DownloadQueue.Source.Fs(FAKE_PC, loc, quiet = true)) { RecordingSink("s", Collections.synchronizedList(mutableListOf())) }
        suspend fun end(id: Int) = queue.state.first { val s = it[id]; s is DownloadStatus.Done || s is DownloadStatus.Failed }[id]
        fake.fsHash = { HashAnswer("0".repeat(64), f.size, 0) }
        save(1)
        assertEquals(DownloadStatus.Failed(DownloadFail.NOT_INTACT), end(1))
        fake.plans += FakeDownloadApi.Plan(httpCode = 404)
        save(2)
        assertEquals(DownloadStatus.Failed(DownloadFail.GONE_FROM_PC), end(2))
        fake.fsHash = null
        save(3)
        assertTrue(end(3) is DownloadStatus.Done)
        assertTrue("$lines", lines.size >= 5 && lines.none { "secret" in it })
    }

    /** 2.3 Ph45 (design §2.5): 503 and another device at the address are not failures; but nobody waits for ever. */
    @Test
    fun refusedForNowIsTriedAgain() = runTest {
        val env = Env(this)
        val f = env.file(1, "a.mp4")
        env.fake.plans += listOf(FerryException.Closed(), FerryException.Busy(), FerryException.WrongDevice()).map { FakeDownloadApi.Plan(refusal = it) }
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Done("saved-a.mp4#4", "uri-a.mp4#4"), env.awaitEnd(1))
        val g = env.file(2, "b.mp4")
        env.fake.plans += List(2_000) { FakeDownloadApi.Plan(refusal = FerryException.Closed()) }
        val from = testScheduler.currentTime
        env.queue.enqueue(g, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.PC_NOT_FOUND), env.awaitEnd(2))
        assertTrue(testScheduler.currentTime - from in 30 * 60_000L..31 * 60_000L)
        env.assertContract()
    }

    @Test
    fun enqueueTwiceIsOneDownload() = runTest {
        val env = Env(this)
        val f = env.file(1, "a.jpg")
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        env.awaitEnd(1)
        assertEquals(1, env.fake.calls.get())
    }

    @Test
    fun shortBodyIsAbortedNotCommitted() = runTest { // [B7]
        val env = Env(this)
        val f = env.file(1, "short.mp4")
        env.fake.plans += FakeDownloadApi.Plan(deliver = f.size - 10)
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.CHANGED_ON_PC), env.awaitEnd(1))
        val s = env.sinksOf("short.mp4").single()
        assertTrue(s.aborted)
        assertFalse(s.committed)
        assertEquals(listOf("short.mp4#1:open", "short.mp4#1:close", "short.mp4#1:abort"), env.events)
        env.assertContract()
    }

    @Test
    fun wrongContentLengthIsAbortedNotCommitted() = runTest { // [B7]
        val env = Env(this)
        val f = env.file(1, "x.mp4")
        env.fake.plans += FakeDownloadApi.Plan(contentLength = f.size + 1)
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.CHANGED_ON_PC), env.awaitEnd(1))
        val s = env.sinksOf("x.mp4").single()
        assertTrue(s.aborted)
        assertFalse(s.committed)
        assertFalse(s.opened)
    }

    @Test
    fun dropWhilePcGoneRestartsFromZeroInFreshSink() = runTest { // [H20]
        val env = Env(this)
        val f = env.file(1, "big.mp4", 1_000_000)
        env.fake.plans += FakeDownloadApi.Plan(dropAt = 256 * 1024, reachableAfterDrop = false)
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        env.queue.waitingForPc.first { it }
        testScheduler.advanceTimeBy(10_000)
        assertEquals(DownloadStatus.Queued, env.queue.state.value[1])
        env.fake.reachable = true
        assertEquals(DownloadStatus.Done("saved-big.mp4#2", "uri-big.mp4#2"), env.awaitEnd(1))
        val (first, second) = env.sinksOf("big.mp4")
        assertTrue(first.aborted && !first.committed)
        assertTrue(first.data.size() in 1 until f.size)
        assertTrue(second.committed)
        assertArrayEquals(env.bytes.getValue(f.url), second.data.toByteArray()) // from zero, not appended
        assertTrue(env.waitedForPc)
        assertFalse(env.queue.waitingForPc.value)
        env.assertContract()
    }

    @Test
    fun dropWhilePcAnswersRetriesAtOnceThenGivesUp() = runTest {
        val env = Env(this)
        val f = env.file(1, "a.mp4")
        repeat(3) { env.fake.plans += FakeDownloadApi.Plan(dropAt = 64 * 1024) }
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.KEPT_DROPPING), env.awaitEnd(1))
        assertEquals(3, env.fake.calls.get())
        assertTrue(env.sinksOf("a.mp4").all { it.aborted && !it.committed })
        assertFalse(env.waitedForPc)
        env.assertContract()
    }

    @Test
    fun oneDropWhilePcAnswersThenSaved() = runTest {
        val env = Env(this)
        val f = env.file(1, "a.mp4")
        env.fake.plans += FakeDownloadApi.Plan(dropAt = 64 * 1024)
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Done("saved-a.mp4#2", "uri-a.mp4#2"), env.awaitEnd(1))
    }

    @Test
    fun pcGoneFor30MinFails() = runTest {
        val env = Env(this)
        val f = env.file(1, "a.mp4")
        env.fake.plans += FakeDownloadApi.Plan(dropAt = 64 * 1024, reachableAfterDrop = false)
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        val t0 = testScheduler.currentTime
        assertEquals(DownloadStatus.Failed(DownloadFail.PC_NOT_FOUND), env.awaitEnd(1))
        val waited = testScheduler.currentTime - t0
        assertTrue("waited $waited ms", waited in 30 * 60_000L..30 * 60_000L + 10_000)
        assertTrue("rediscovered ${env.rediscoverTimes.size}×", env.rediscoverTimes.size in 55..61)
        assertEquals(1, env.sinksOf("a.mp4").size)
    }

    /** R201: at the end of the wait the PC is asked once more (the phone may have slept through it). */
    @Test
    fun pcBackAtTheEndOfTheWaitIsStillUsed() = runTest {
        val env = Env(this)
        val f = env.file(1, "a.mp4")
        env.fake.plans += FakeDownloadApi.Plan(dropAt = 64 * 1024, reachableAfterDrop = false)
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        launch {
            delay(30 * 60_000L - 1_000)
            env.fake.reachable = true
        }
        assertTrue(env.awaitEnd(1) is DownloadStatus.Done)
    }

    @Test
    fun rediscoveredClientIsUsed() = runTest {
        lateinit var moved: FakeDownloadApi
        val env = Env(this) { moved } // re-discovery finds the PC at a new address
        val f = env.file(1, "a.mp4")
        moved = FakeDownloadApi { env.bytes.getValue(it) }
        env.fake.plans += FakeDownloadApi.Plan(dropAt = 64 * 1024, reachableAfterDrop = false)
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Done("saved-a.mp4#2", "uri-a.mp4#2"), env.awaitEnd(1))
        assertEquals(1, moved.calls.get())
        assertEquals(1, env.fake.calls.get())
        assertArrayEquals(env.bytes.getValue(f.url), env.sinksOf("a.mp4")[1].data.toByteArray())
    }

    @Test
    fun cancelRunningAbortsAfterClose() = runTest {
        val env = Env(this)
        val a = env.file(1, "a.mp4")
        val b = env.file(2, "b.mp4")
        val hold = FakeDownloadApi.Plan(holdAt = 128 * 1024)
        env.fake.plans += hold
        env.queue.enqueue(a, FROM_OUTBOX, env.factory)
        env.queue.enqueue(b, FROM_OUTBOX, env.factory)
        env.await(1) { it is DownloadStatus.Running && it.got > 0 } // body started (progress is throttled to 250 ms)
        env.queue.cancel(1)
        assertEquals(DownloadStatus.Cancelled, env.awaitEnd(1))
        val s = env.sinksOf("a.mp4").single()
        assertTrue(s.aborted && !s.committed)
        assertEquals(listOf("a.mp4#1:open", "a.mp4#1:close", "a.mp4#1:abort"), env.events.filter { it.startsWith("a.mp4") })
        assertEquals(DownloadStatus.Done("saved-b.mp4#1", "uri-b.mp4#1"), env.awaitEnd(2))
        env.assertContract()
    }

    @Test
    fun cancelQueuedAndCancelAll() = runTest {
        val env = Env(this)
        val files = (1..4).map { env.file(it, "f$it.jpg") }
        val hold = FakeDownloadApi.Plan(holdAt = 64 * 1024)
        env.fake.plans += hold
        for (f in files) env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        env.await(1) { it is DownloadStatus.Running && it.got > 0 } // the fake has taken the "hold" plan
        env.queue.cancel(2)
        assertEquals(DownloadStatus.Cancelled, env.queue.state.value[2])
        env.queue.cancelAll()
        for (id in listOf(1, 3, 4)) assertEquals(DownloadStatus.Cancelled, env.awaitEnd(id))
        assertEquals(1, env.fake.calls.get())
        assertTrue(env.sinks.none { it.committed })
        env.assertContract()
        // the queue still works afterwards
        val f5 = env.file(5, "f5.jpg")
        env.queue.enqueue(f5, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Done("saved-f5.jpg#1", "uri-f5.jpg#1"), env.awaitEnd(5))
    }

    @Test
    fun notEnoughSpaceFailsAndNextRuns() = runTest {
        val env = Env(this)
        val a = env.file(1, "a.mp4")
        val b = env.file(2, "b.mp4")
        env.queue.enqueue(a, FROM_OUTBOX) { throw FerryException.NotEnoughSpace(it.size, 10) }
        env.queue.enqueue(b, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.NOT_ENOUGH_SPACE), env.awaitEnd(1))
        assertEquals(DownloadStatus.Done("saved-b.mp4#1", "uri-b.mp4#1"), env.awaitEnd(2))
    }

    @Test
    fun goneFromPcIs404() = runTest {
        val env = Env(this)
        env.fake.plans += FakeDownloadApi.Plan(httpCode = 404)
        env.queue.enqueue(env.file(1, "a.mp4"), FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.GONE_FROM_PC), env.awaitEnd(1))
        assertTrue(env.sinks.single().aborted)
    }

    @Test
    fun progressIsReported() = runTest {
        val env = Env(this)
        val f = env.file(1, "big.mp4", 5_000_000)
        val seen = Collections.synchronizedList(mutableListOf<DownloadStatus?>())
        backgroundScope.launch { env.queue.state.collect { seen += it[1] } }
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        env.awaitEnd(1)
        val running = seen.filterIsInstance<DownloadStatus.Running>()
        assertTrue("progress updates: ${running.size}", running.size >= 3)
        assertEquals(running.map { it.got }.sorted(), running.map { it.got })
        assertTrue(running.all { it.total == f.size })
    }

    /** A sink whose stream fails after [failAfter] bytes with [message] (phone storage trouble, Ph7 B58). */
    private class FailingSink(private val failAfter: Int, private val message: String) : DownloadSink {
        var aborted = false
        var committed = false
        var written = 0

        override fun open(): java.io.OutputStream = object : java.io.OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (written + len > failAfter) throw java.io.IOException(message)
                written += len
            }
        }

        override fun commit(): String {
            committed = true
            return "never"
        }

        override fun abort() {
            aborted = true
        }
    }

    @Test
    fun storageWriteErrorFailsAtOnceAsCantSave() = runTest { // B58: not a dropped connection, not retried
        val env = Env(this)
        val f = env.file(1, "a.mp4", 1_000_000)
        val sinks = mutableListOf<FailingSink>()
        env.queue.enqueue(f, FROM_OUTBOX) { FailingSink(200_000, "write failed: EIO (I/O error)").also { sinks += it } }
        assertEquals(DownloadStatus.Failed(DownloadFail.CANT_SAVE), env.awaitEnd(1))
        assertEquals(1, env.fake.calls.get())
        assertEquals(1, sinks.size)
        assertTrue(sinks[0].aborted)
        assertFalse(sinks[0].committed)
    }

    @Test
    fun storageFullMidDownloadIsNotEnoughSpace() = runTest { // B58
        val env = Env(this)
        val f = env.file(1, "a.mp4", 1_000_000)
        val sinks = mutableListOf<FailingSink>()
        env.queue.enqueue(f, FROM_OUTBOX) { FailingSink(300_000, "write failed: ENOSPC (No space left on device)").also { sinks += it } }
        assertEquals(DownloadStatus.Failed(DownloadFail.NOT_ENOUGH_SPACE), env.awaitEnd(1))
        assertEquals(1, env.fake.calls.get())
        assertTrue(sinks.single().aborted)
    }

    @Test
    fun noSpaceIsFoundInTheCauseChain() {
        assertTrue(SinkWriter.isNoSpace(java.io.IOException("x", java.io.IOException("No space left on device"))))
        assertFalse(SinkWriter.isNoSpace(java.io.IOException("Broken pipe")))
    }

    // ------------------------------------------------------------------ 2.3 Ph49b (rule 0): a download belongs to one device

    private val a = DeviceKey("aaaaaaaaaaaaaaaa", "Home PC")
    private val b = DeviceKey("bbbbbbbbbbbbbbbb", "Home PC") // the same name, another PC

    /** Two PCs with the same places and names, but other bytes in them. [at] = who answers at the address the app has for a device. */
    private inner class Two(scope: TestScope) {
        val clock = Clock { scope.testScheduler.currentTime }
        val pcA = FakeDownloadApi { Random(1).nextBytes(300_000) }.also { it.id = a.id; it.name = a.name }
        val pcB = FakeDownloadApi { Random(2).nextBytes(300_000) }.also { it.id = b.id; it.name = b.name }
        val at = HashMap<DeviceKey, FakeDownloadApi>()
        val asked = mutableListOf<DeviceKey>()
        var find: (DeviceKey) -> FerryApi? = { null }
        val sinks = mutableListOf<RecordingSink>()
        val queue = DownloadQueue(scope.backgroundScope, { at[it] }, { asked += it; find(it) }, clock, log = { println("[${clock.nowMs()}] $it") })

        fun file(id: Int) = OutFile(id, "film.mp4", 300_000, url = "/api/v1/fs/file?root=D&p=film.mp4")
        fun save(id: Int, from: DeviceKey) = queue.enqueue(file(id), DownloadQueue.Source.Fs(from, app.ferry.core.fs.FsLoc("D", listOf("film.mp4")))) {
            RecordingSink("$id#${sinks.count { s -> s.label.startsWith("$id#") } + 1}", Collections.synchronizedList(mutableListOf())).also { s -> sinks += s }
        }
        suspend fun end(id: Int) = queue.state.first { val s = it[id]; s is DownloadStatus.Done || s is DownloadStatus.Failed || s is DownloadStatus.Cancelled }[id]
        fun kept(id: Int) = sinks.single { it.label.startsWith("$id#") && it.committed }.data.toByteArray()
    }

    @Test
    fun aBrokenOffDownloadNeverGoesOnFromAnotherDevice() = runTest {
        val t = Two(this)
        t.at[a] = t.pcA
        t.pcA.plans += FakeDownloadApi.Plan(dropAt = 128 * 1024, reachableAfterDrop = false)
        t.save(1, a)
        t.queue.waitingForPc.first { it }
        t.at[a] = t.pcB // B has A's address now; and whatever is found by a careless search is B, too
        t.find = { t.pcB }
        testScheduler.advanceTimeBy(20 * 60_000L)
        assertEquals(DownloadStatus.Queued, t.queue.state.value[1])
        assertEquals("nothing is asked of the other PC", 0, t.pcB.calls.get())
        assertTrue("it is looked for by its own key", t.asked.isNotEmpty() && t.asked.all { it == a })
        t.pcA.reachable = true
        t.find = { t.pcA } // A is back at another address
        assertEquals(DownloadStatus.Done("saved-1#2", "uri-1#2"), t.end(1))
        assertArrayEquals(Random(1).nextBytes(300_000), t.kept(1))
        assertEquals(0, t.pcB.calls.get())
    }

    @Test
    fun aDeviceThatNeverComesBackEndsNotFound() = runTest {
        val t = Two(this)
        t.at[a] = t.pcB
        t.save(1, a)
        assertEquals(DownloadStatus.Failed(DownloadFail.PC_NOT_FOUND), t.end(1))
        assertEquals(0, t.pcB.calls.get())
        assertTrue("no file was begun", t.sinks.isEmpty())
    }

    @Test
    fun aPhoneIsNotThePcOfThatName() = runTest {
        val t = Two(this)
        val old = DeviceKey(null, "Home PC") // a 2.2 PC: a name is all there is
        t.at[old] = t.pcB.also { it.type = "phone" }
        t.save(1, old)
        assertEquals(DownloadStatus.Failed(DownloadFail.PC_NOT_FOUND), t.end(1))
        assertEquals(0, t.pcB.calls.get())
    }

    /** A 2.2 PC is known by its name; the first answer with an id binds the download to that one. */
    @Test
    fun aNameBecomesTheIdAtTheFirstAnswer() = runTest {
        val t = Two(this)
        val old = DeviceKey(null, "Home PC")
        t.at[old] = t.pcA
        t.pcA.plans += FakeDownloadApi.Plan(dropAt = 128 * 1024, reachableAfterDrop = false)
        t.save(1, old)
        t.queue.waitingForPc.first { it }
        t.at[old] = t.pcB // the other PC of the same name
        t.find = { t.pcB }
        testScheduler.advanceTimeBy(10 * 60_000L)
        assertEquals(0, t.pcB.calls.get())
        assertEquals(a, t.queue.device)
        t.pcA.reachable = true
        t.find = { t.pcA }
        assertTrue(t.end(1) is DownloadStatus.Done)
        assertArrayEquals(Random(1).nextBytes(300_000), t.kept(1))
    }

    @Test
    fun aSilentDeviceDoesNotHoldUpTheFilesOfAnotherOne() = runTest {
        val t = Two(this)
        t.pcA.reachable = false
        t.at[a] = t.pcA
        t.at[b] = t.pcB
        t.save(1, a)
        t.save(2, a)
        t.save(3, b)
        assertTrue(t.end(3) is DownloadStatus.Done)
        assertTrue("both of A let it go first: ${testScheduler.currentTime}", testScheduler.currentTime in 120_000L..130_000L)
        assertArrayEquals(Random(2).nextBytes(300_000), t.kept(3))
        assertEquals(DownloadStatus.Queued, t.queue.state.value[2])
        t.pcA.reachable = true
        assertTrue(t.end(1) is DownloadStatus.Done && t.end(2) is DownloadStatus.Done)
        for (id in 1..2) assertArrayEquals(Random(1).nextBytes(300_000), t.kept(id))
        assertEquals(1, t.pcB.calls.get())
    }

    /** Two silent devices take turns, and still nobody waits longer than the limit in all. */
    @Test
    fun turnsEndToo() = runTest {
        val t = Two(this)
        t.at[a] = t.pcA.also { it.reachable = false }
        t.at[b] = t.pcB.also { it.reachable = false }
        t.save(1, a)
        t.save(2, b)
        assertEquals(DownloadStatus.Failed(DownloadFail.PC_NOT_FOUND), t.end(1))
        assertEquals(DownloadStatus.Failed(DownloadFail.PC_NOT_FOUND), t.end(2))
        assertTrue("${testScheduler.currentTime}", testScheduler.currentTime in 59 * 60_000L..63 * 60_000L)
    }

    @Test
    fun cancelWhileItLetsOthersGoFirst() = runTest {
        val t = Two(this)
        t.at[a] = t.pcA.also { it.reachable = false }
        val hold = FakeDownloadApi.Plan(holdAt = 64 * 1024)
        t.pcB.plans += hold
        t.at[b] = t.pcB
        t.save(1, a)
        t.save(2, b)
        t.queue.state.first { it[2] is DownloadStatus.Running }
        assertEquals(DownloadStatus.Queued, t.queue.state.value[1])
        t.queue.cancel(1)
        assertEquals(DownloadStatus.Cancelled, t.queue.state.value[1])
        hold.gate.complete(Unit)
        assertTrue(t.end(2) is DownloadStatus.Done)
        t.pcA.reachable = true
        testScheduler.advanceTimeBy(120_000)
        assertEquals(0, t.pcA.calls.get())
    }
}
