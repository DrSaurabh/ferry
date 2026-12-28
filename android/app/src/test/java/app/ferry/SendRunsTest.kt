package app.ferry

import app.ferry.core.Clock
import app.ferry.core.HostPort
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.Devices
import app.ferry.core.download.DownloadSink
import app.ferry.core.model.AppInfo
import app.ferry.core.model.CheckBatchReply
import app.ferry.core.model.CheckFile
import app.ferry.core.model.CheckResult
import app.ferry.core.model.OutboxList
import app.ferry.core.model.PcInfo
import app.ferry.core.model.UploadReply
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.core.queue.QueueFiles
import app.ferry.core.queue.QueueItem
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.OpenedSource
import app.ferry.core.upload.Phase
import app.ferry.core.upload.SourceMeta
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.UploadEngine
import app.ferry.core.upload.UploadItem
import app.ferry.core.upload.UploadSource
import app.ferry.core.upload.UploadTarget
import app.ferry.queue.CopyFs
import app.ferry.queue.PendingCopier
import app.ferry.queue.QueueKeeper
import app.ferry.queue.QueueWaits
import app.ferry.queue.SendQueues
import app.ferry.send.Run
import app.ferry.send.RunItem
import app.ferry.send.RunState
import app.ferry.send.SendRuns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException

/**
 * 2.3 Ph49a (rule 0, design §1.7): one send belongs to one device. Every test looks at what the devices **have**, by name and
 * content: the right files, each once, and nothing of another device's send. The engine, the queue files and their keepers are
 * the real ones; only the devices and the time are made up. What the app "knows" as the chosen PC is changed on purpose, and is
 * offered to every run as a first address: a run that believed it would send to the wrong device and fail here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SendRunsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A device at home. */
    private class Dev(val id: String?, val name: String, val type: String, host: String) : FerryApi {
        override val base = HostPort(host)
        var on = true
        var fails: String? = null
        /** The upload stands still before its end until this is done. */
        var gate: CompletableDeferred<Unit>? = null
        val has = LinkedHashMap<String, String>()
        var uploads = 0
        val key get() = DeviceKey.of(id, name)
        val target get() = UploadTarget.of(key, type)

        private fun down(): Nothing = throw FerryException.Unreachable(ConnectException("off"))

        override suspend fun info(timeoutMs: Long): PcInfo {
            delay(5)
            if (!on) down()
            return PcInfo(app = "ferry", protocol = 2, version = "2.3.0", name = name, deviceType = type, freeBytes = 1L shl 40, id = id)
        }

        override suspend fun checkBatch(files: List<CheckFile>): CheckBatchReply {
            delay(5)
            if (!on) down()
            return CheckBatchReply(ok = true, results = files.map { CheckResult(if (has[it.name]?.length?.toLong() == it.size) it.name else null) }, neededBytes = 0, freeBytes = 1L shl 40)
        }

        override suspend fun upload(item: UploadItem, opened: OpenedSource, onProgress: (Long) -> Unit): UploadReply {
            val bytes = opened.stream.readBytes().decodeToString()
            repeat(10) {
                delay(100)
                if (!on) throw FerryException.ConnectionLost(false, 0, IOException("cut"))
            }
            gate?.await()
            if (item.name == fails) throw FerryException.Http(500, "no")
            uploads++
            assertNull("${item.name} came twice to $name", has.put(item.name, bytes))
            onProgress(item.size)
            return UploadReply("saved", item.name, item.size)
        }

        override suspend fun outbox(): OutboxList = throw UnsupportedOperationException()
        override suspend fun appInfo(): AppInfo? = throw UnsupportedOperationException()
        override suspend fun download(urlPath: String, expectedSize: Long, sink: DownloadSink, onProgress: (Long) -> Unit): String = throw UnsupportedOperationException()
        override fun absoluteUrl(urlPath: String) = "http://$base$urlPath"
    }

    private val pcA = Dev("aaaaaaaaaaaaaaaa", "Home PC", Device.PC, "10.0.0.1")
    private val phoneB = Dev("bbbbbbbbbbbbbbbb", "Mia's phone", Device.PHONE, "10.0.0.2")
    private val pcC = Dev("cccccccccccccccc", "Office", Device.PC, "10.0.0.3")
    private val pcOld = Dev(null, "Old PC", Device.PC, "10.0.0.4")
    private val all = listOf(pcA, phoneB, pcC, pcOld)

    /** The PC the app shows as chosen; the runs must not care. */
    private var chosen: Dev = pcA
    /** Shared files can be read as long as the process lives that got them. */
    private var process = 0
    private var waits: String? = null

    /** [threads]: real threads and real time instead of the test's. */
    private inner class App(t: TestScope, threads: Boolean = false) {
        val me = ++process
        private val job = CoroutineScope((if (threads) Dispatchers.Default else t.backgroundScope.coroutineContext) + Job())
        private val now: () -> Long = if (threads) System::currentTimeMillis else ({ t.testScheduler.currentTime })
        val events = mutableListOf<String>()
        val queued = mutableListOf<String>()
        var checksEnded = 0
        val queues = SendQueues(tmp.root, QueueWaits({ waits }, { waits = it }), { left -> if (left == 0) checksEnded++ }, ::println)
        private val fs = object : CopyFs {
            override fun freeBytes() = Long.MAX_VALUE / 4
            override fun open(item: QueueItem): InputStream = read(item.ref).byteInputStream()
            override fun write(path: String, src: InputStream) = File(tmp.root, path).run { parentFile!!.mkdirs(); writeBytes(src.readBytes()) }
            override fun delete(path: String) { File(tmp.root, path).delete() }
            override fun exists(path: String) = File(tmp.root, path).exists()
        }
        val runs: SendRuns = SendRuns(
            api = { chosen },
            rediscover = { to -> all.filter { it.on && Devices.fits(to.key, it.id, it.name, it.type) }.singleOrNull().also { delay(200) } ?: if (to.key.unknown) chosen.takeIf { it.on } else null },
            queues = queues,
            newKeeper = { s, pc -> QueueKeeper(s, { PendingCopier(fs) }, pc, now, ::println) },
            prepare = { throw UnsupportedOperationException() },
            load = { q, id -> q.items.map { i -> id(i).let { n -> RunItem(upload(n, i), i.copy(id = n)) } } },
            log = { println("${now()} $it") },
            event = { name, kv -> events += name + " " + kv.joinToString(" ") { "${it.first}=${it.second}" } },
            onQueued = { queued += it },
            scope = job,
            clock = Clock { now() },
        )

        private fun read(ref: String): String = when {
            ref.startsWith(QueueItem.COPY) -> File(tmp.root, ref.removePrefix(QueueItem.COPY)).readText()
            ref.startsWith(QueueItem.URI) -> ref.removePrefix(QueueItem.URI).split('|').let { (p, text) -> if (p.toInt() == me) text else throw IOException("the grant is gone") }
            else -> ref.removePrefix(QueueItem.MEDIA)
        }

        private fun upload(id: Long, q: QueueItem) = UploadItem(id, object : UploadSource {
            override val displayName = q.name
            override fun open() = object : OpenedSource {
                val text = read(q.ref)
                override val length = text.length.toLong()
                override val stream = text.byteInputStream()
                override fun close() {}
            }
            override fun refresh() = SourceMeta(q.size, q.mtimeMs)
        }, q.name, q.size, q.mtimeMs, ref = q.ref.takeIf { it.startsWith(QueueItem.COPY) })

        /** A photo of the phone, or a file that another app shared. */
        fun item(name: String, shared: Boolean = false): RunItem {
            val text = "content of $name"
            val q = QueueItem(name, text.length.toLong(), 5, ref = if (shared) "${QueueItem.URI}$me|$text" else QueueItem.MEDIA + text, id = runs.newId())
            return RunItem(upload(q.id, q), q)
        }

        fun send(to: UploadTarget, vararg names: String): Long = runs.addItems(names.map { item(it) }, to)
        fun run(id: Long): Run? = runs.runs.value.firstOrNull { it.id == id }
        fun file(d: Dev) = File(tmp.root, QueueFiles.fileName(QueueFiles.fileKey(d.key)))
        fun waiting(d: Dev): List<String> = queues.store(d.key).read()?.items?.map { it.name }.orEmpty()
        fun lines() = events.filter { it.startsWith("send.line") }.map { it.removePrefix("send.line event=") }

        /** Android ends the process. */
        fun kill() = job.cancel()
    }

    private suspend fun TestScope.until(what: String, ms: Long = 60_000, cond: () -> Boolean) {
        val end = testScheduler.currentTime + ms
        while (!cond()) {
            assertTrue("not in time: $what", testScheduler.currentTime < end)
            delay(50)
        }
    }

    private suspend fun TestScope.idle(a: App, ms: Long = 120_000) = until("everything sent", ms) { !a.runs.busy }.also { delay(1_000) }

    private fun has(d: Dev, vararg names: String) = assertEquals("${d.name} has exactly its files", names.associateWith { "content of $it" }.toSortedMap(), d.has.toSortedMap())
    private fun nothingLeft() = assertEquals("files left behind", emptyList<String>(), tmp.root.walk().filter { it.isFile }.map { it.name }.toList())

    /**
     * CI, 2026-12-28: the send to PC A had ended, and the Retry to the phone stood in line for ever. The engine's publisher had
     * overwritten "Finished" with its snapshot from just before, so A's run counted as the running one until Ferry was closed.
     * Real threads; why the monitor is held: see `UploadEngineThreadsTest`.
     */
    @Test fun aSendThatHasEndedNeverKeepsTheLineShut() = runTest {
        val a = App(this, threads = true)
        val gate = CompletableDeferred<Unit>()
        pcA.gate = gate
        fun soon(what: String, cond: () -> Boolean) {
            val end = System.nanoTime() + 15_000_000_000
            while (!cond()) {
                assertTrue("not in time: $what", System.nanoTime() < end)
                Thread.sleep(20)
            }
        }
        val one = a.send(pcA.target, "a1")
        soon("a1 on its way") { a.run(one)?.engine?.items?.any { it.status is ItemStatus.Sending } == true }
        Thread.sleep(1_200) // Dev.upload has come to its gate
        synchronized(engineState(a.runs)) {
            Thread.sleep(1_500) // the publisher looks at the running send at least once in this time …
            gate.complete(Unit) // … and only then the send ends
            Thread.sleep(200)
        }
        soon("a1 is there") { pcA.has.isNotEmpty() }
        Thread.sleep(500)
        val two = a.send(phoneB.target, "b1")
        soon("b1 is there, and the line empty; ${a.lines()}") { phoneB.has.isNotEmpty() && !a.runs.busy }
        has(pcA, "a1")
        has(phoneB, "b1")
        assertEquals(1, pcA.uploads)
        assertEquals(1, phoneB.uploads)
        assertEquals(listOf(RunState.Finished, RunState.Finished), listOf(one, two).map { a.run(it)?.state })
        a.kill()
    }

    /** The state flow of the only run's engine; nothing outside the tests needs it. */
    private fun engineState(runs: SendRuns): Any {
        val slot = (SendRuns::class.java.getDeclaredField("slots").apply { isAccessible = true }.get(runs) as List<*>).single()!!
        return (slot.javaClass.getDeclaredField("engine").apply { isAccessible = true }.get(slot) as UploadEngine).state
    }

    @Test fun aQueueForAWaitsWhilePhoneBAndPcCGetTheirs() = runTest {
        pcA.on = false
        val a = App(this)
        a.send(pcA.target, "a1", "a2")
        until("waits for A") { a.runs.state.value?.phase == Phase.WaitingForPc }
        a.send(phoneB.target, "b1", "b2", "b3")
        a.send(pcC.target, "c1")
        idle(a)
        has(phoneB, "b1", "b2", "b3")
        has(pcC, "c1")
        has(pcA)
        assertEquals(listOf("a1", "a2"), a.waiting(pcA))
        assertEquals("its check is armed", listOf(pcA.id!!), a.queued)
        assertTrue(a.lines().toString(), a.lines().containsAll(listOf("to_queue type=pc n=2", "wait type=phone n=3", "start type=phone n=3", "wait type=pc n=1", "start type=pc n=1")))
        // A comes back: the check sends its queue, and only to A although C is chosen now
        pcA.on = true
        chosen = pcC
        assertTrue(a.runs.resumeQueue(pcA.key, "worker"))
        idle(a)
        has(pcA, "a1", "a2")
        has(phoneB, "b1", "b2", "b3")
        has(pcC, "c1")
        assertEquals(1, a.checksEnded)
        nothingLeft()
    }

    @Test fun aSendToBWaitsUntilTheRunningOneToAHasEnded() = runTest {
        val a = App(this)
        val one = a.send(pcA.target, "a1", "a2", "a3", "a4")
        until("A gets files") { pcA.has.isNotEmpty() }
        val two = a.send(phoneB.target, "b1")
        assertEquals(RunState.Running, a.run(one)!!.state)
        assertEquals(RunState.InLine, a.run(two)!!.state)
        assertEquals("Next: 1 file", 1, a.run(two)!!.files)
        a.send(pcA.target, "a5") // the same device: joins the running one
        a.send(phoneB.target, "b2") // and the one in line
        assertEquals(2, a.runs.runs.value.size)
        assertEquals(2, a.run(two)!!.files)
        idle(a)
        has(pcA, "a1", "a2", "a3", "a4", "a5")
        has(phoneB, "b1", "b2")
        assertEquals("both cards stay until Done", listOf(one, two), a.runs.runs.value.map { it.id })
        assertEquals("the last one is in front", two, SendRuns.front(a.runs.runs.value)!!.id)
        // Ph52: what the delete check starts from lives as long as the card, each send its own
        assertEquals(a.run(one)!!.engine!!.items.map { QueueItem.MEDIA + "content of " + it.name }, a.run(one)!!.engine!!.items.map { a.runs.refs(one)[it.id] })
        assertTrue(a.runs.refs(two).keys.none { it in a.runs.refs(one) })
        a.runs.done(two)
        a.runs.done(one)
        assertTrue("gone with Done", a.runs.refs(one).isEmpty() && a.runs.refs(two).isEmpty())
        assertTrue(a.runs.runs.value.isEmpty())
        nothingLeft()
    }

    @Test fun aRunInLineIsItsFileAndTouchesNoOther() = runTest {
        pcOld.on = false
        val a = App(this)
        a.send(pcOld.target, "o1")
        until("waits") { a.runs.state.value?.phase == Phase.WaitingForPc }
        val other = lazy { a.file(pcOld).readText() }
        a.send(pcA.target, "a1", "a2")
        until("the old PC's rest is in its queue") { a.queued.isNotEmpty() }
        assertEquals(listOf("o1"), a.waiting(pcOld))
        other.value
        a.send(pcC.target, "c1", "c2")
        assertEquals("written at once", listOf("c1", "c2"), a.waiting(pcC))
        assertEquals(listOf(pcA.key, pcC.key), a.runs.runs.value.filter { it.state != RunState.Finished }.map { it.target.key })
        idle(a)
        has(pcA, "a1", "a2")
        has(pcC, "c1", "c2")
        has(pcOld)
        assertEquals("the other queue is byte for byte the same", other.value, a.file(pcOld).readText())
        assertEquals(1, a.queues.read().size)
    }

    @Test fun aNewSendTakesTheQueueOfItsPcAlongOnce() = runTest {
        pcA.on = false
        val a = App(this)
        a.runs.addItems(listOf(a.item("shared", shared = true), a.item("a1")), pcA.target)
        until("waits") { a.runs.state.value?.phase == Phase.WaitingForPc }
        a.runs.handOver()
        assertTrue(a.runs.saveQueue())
        idle(a)
        pcA.on = true
        val run = a.send(pcA.target, "a2")
        assertFalse("the check starts nothing while a run goes", a.runs.resumeQueue(pcA.key, "worker"))
        idle(a)
        has(pcA, "shared", "a1", "a2")
        assertEquals("one summary", 3, a.run(run)!!.engine!!.summary!!.saved)
        assertEquals("the waiting card is gone", 1, a.runs.runs.value.size)
        nothingLeft()
    }

    @Test fun theCheckStartsNothingWhileTheLineIsNotEmpty() = runTest {
        pcA.on = false
        val a = App(this)
        a.send(pcA.target, "a1")
        until("waits") { a.runs.state.value?.phase == Phase.WaitingForPc }
        a.send(phoneB.target, "b1", "b2")
        until("B runs") { a.runs.state.value?.deviceType == Device.PHONE }
        pcA.on = true
        repeat(3) { assertFalse(a.runs.resumeQueue(pcA.key, "worker")) }
        idle(a)
        has(pcA)
        has(phoneB, "b1", "b2")
        assertTrue(a.runs.resumeQueue(pcA.key, "worker"))
        assertFalse("not a second time", a.runs.resumeQueue(pcA.key, "app"))
        idle(a)
        has(pcA, "a1")
        assertFalse("nothing waits any more", a.runs.resumeQueue(pcA.key, "worker"))
    }

    @Test fun cancelInLineEndsOnlyThatOne() = runTest {
        val a = App(this)
        a.send(pcA.target, "a1", "a2", "a3")
        val c = a.runs.addItems(listOf(a.item("c1", shared = true)), pcC.target)
        a.send(phoneB.target, "b1")
        until("c1 is copied") { File(tmp.root, "pending").list()?.size == 1 }
        a.runs.cancel(c)
        assertNull(a.run(c))
        assertFalse(a.file(pcC).exists())
        assertEquals("its copy went, too", 0, File(tmp.root, "pending").list()!!.size)
        idle(a)
        has(pcA, "a1", "a2", "a3")
        has(phoneB, "b1")
        has(pcC)
    }

    @Test fun cancelOnTheRunningOneEndsOnlyThatOne() = runTest {
        val a = App(this)
        val one = a.send(pcA.target, "a1", "a2", "a3", "a4")
        a.send(pcC.target, "c1")
        until("A gets files") { pcA.has.isNotEmpty() }
        a.runs.cancel(one)
        val again = a.send(pcA.target, "a9") // right after the Cancel: a send of its own, without the cancelled files
        idle(a)
        assertEquals(StopReason.Cancelled, a.run(one)!!.engine!!.summary!!.stop)
        assertTrue(again != one)
        assertFalse("a4" in pcA.has)
        assertTrue("a9" in pcA.has)
        has(pcC, "c1")
        nothingLeft()
    }

    @Test fun theProcessEndsWhileOneRunsAndOneIsInLine() = runTest {
        val first = App(this)
        first.send(pcA.target, "a1", "a2", "a3", "a4")
        first.runs.addItems(listOf(first.item("c1", shared = true), first.item("c2")), pcC.target)
        until("two are at A, the shared one is copied") { pcA.has.size >= 2 && first.queues.store(pcC.key).read()?.items?.any { it.isCopy } == true }
        delay(300)
        first.kill()
        val gotA = pcA.has.keys.toList()
        chosen = pcC
        val a = App(this)
        a.queues.takeOver("your PC", 0)
        assertEquals("nothing to sweep: every copy is named", 0, a.queues.sweepOrphans())
        val files = a.queues.read().keys.toList()
        assertEquals(setOf(pcA.id, pcC.id), files.toSet())
        assertEquals(listOf("a1", "a2", "a3", "a4") - gotA.toSet(), a.waiting(pcA) - gotA.toSet())
        assertTrue(a.runs.resumeQueues(files, "app"))
        idle(a)
        has(pcA, "a1", "a2", "a3", "a4")
        has(pcC, "c1", "c2")
        nothingLeft()
    }

    @Test fun retryAfterTheDefaultPcChangedGoesToTheOldOne() = runTest {
        pcA.fails = "a2"
        val a = App(this)
        val one = a.send(pcA.target, "a1", "a2")
        idle(a)
        assertEquals(1, a.run(one)!!.engine!!.summary!!.failed)
        pcA.fails = null
        chosen = pcC
        assertTrue(a.runs.retry(one))
        idle(a)
        has(pcA, "a1", "a2")
        has(pcC)
        assertEquals("the same card", 2, a.run(one)!!.engine!!.summary!!.saved)
        nothingLeft()
    }

    @Test fun retryOnAnOlderCardAfterAnotherRun() = runTest {
        pcA.fails = "a2"
        val a = App(this)
        val old = a.runs.addItems(listOf(a.item("a1"), a.item("a2", shared = true)), pcA.target)
        until("a1 is there") { "a1" in pcA.has }
        idle(a)
        a.send(phoneB.target, "b1")
        idle(a)
        // … and while a third one runs: it waits in line, in A's file
        a.send(pcC.target, "c1", "c2", "c3")
        pcA.fails = null
        a.runs.retry(old)
        assertEquals(RunState.InLine, a.run(old)!!.state)
        assertEquals(listOf("a2"), a.waiting(pcA))
        idle(a)
        has(pcA, "a1", "a2")
        has(phoneB, "b1")
        has(pcC, "c1", "c2", "c3")
        nothingLeft()
    }

    @Test fun retryWhileAnotherSendToTheSamePcRunsJoinsIt() = runTest {
        pcA.fails = "a2"
        val a = App(this)
        val old = a.send(pcA.target, "a1", "a2")
        idle(a)
        pcA.fails = null
        val new = a.send(pcA.target, "a3", "a4", "a5")
        assertTrue(old != new)
        a.runs.retry(old)
        assertEquals("no row twice", listOf("a1"), a.run(old)!!.engine!!.items.map { it.name })
        assertEquals(0, a.run(old)!!.engine!!.summary!!.failed)
        idle(a)
        has(pcA, "a1", "a2", "a3", "a4", "a5")
        assertEquals(4, a.run(new)!!.engine!!.summary!!.saved)
        nothingLeft()
    }

    @Test fun cancelOnARetryInLineKeepsTheCard() = runTest {
        pcA.fails = "a1"
        val a = App(this)
        val old = a.runs.addItems(listOf(a.item("a1", shared = true)), pcA.target)
        idle(a)
        a.send(pcC.target, "c1", "c2", "c3")
        pcA.fails = null
        a.runs.retry(old)
        delay(500)
        a.runs.cancel(old)
        assertEquals(RunState.Finished, a.run(old)!!.state)
        assertFalse(a.file(pcA).exists())
        idle(a)
        has(pcA)
        a.runs.retry(old)
        idle(a)
        has(pcA, "a1")
        has(pcC, "c1", "c2", "c3")
    }

    @Test fun aSilentPhoneMakesRoomAfterAMinuteAndEndsAfterTen() = runTest {
        phoneB.on = false
        val a = App(this)
        val b = a.send(phoneB.target, "b1", "b2")
        until("waits") { a.runs.state.value?.phase == Phase.WaitingForPc }
        val t0 = testScheduler.currentTime
        a.send(pcC.target, "c1")
        delay(55_000)
        has(pcC)
        until("C runs after a minute", 10_000) { pcC.has.isNotEmpty() }
        assertTrue(testScheduler.currentTime - t0 >= 60_000)
        until("B again", 10_000) { a.run(b)!!.state == RunState.Running }
        assertEquals(listOf("wait type=pc n=1", "wait type=phone n=2", "start type=pc n=1", "start type=phone n=2"), a.lines())
        until("B is ended", 12 * 60_000) { a.run(b)!!.state == RunState.Finished }
        val all = testScheduler.currentTime - t0
        assertTrue("10 minutes of silence in all, was ${all / 1000} s", all in 595_000..640_000)
        assertEquals(StopReason.PcNotFound, a.run(b)!!.engine!!.summary!!.stop)
        assertTrue("no queue for a phone", a.queued.isEmpty() && a.queues.read().isEmpty())
        phoneB.on = true
        a.runs.retry(b)
        idle(a)
        has(phoneB, "b1", "b2")
        has(pcC, "c1")
    }

    @Test fun aSilentPhoneThatComesBackGetsItsFilesAfterTheOthers() = runTest {
        phoneB.on = false
        val a = App(this)
        a.send(phoneB.target, "b1")
        until("waits") { a.runs.state.value?.phase == Phase.WaitingForPc }
        a.send(pcC.target, "c1", "c2", "c3", "c4", "c5")
        until("C runs", 70_000) { pcC.has.isNotEmpty() }
        phoneB.on = true
        a.send(phoneB.target, "b2") // joins the parked one
        delay(500)
        has(phoneB)
        idle(a)
        has(pcC, "c1", "c2", "c3", "c4", "c5")
        has(phoneB, "b1", "b2")
    }

    @Test fun aNameBecomesTheIdWithRunAndFile() = runTest {
        // a queue under the id, one under the name (taken over from 2.2), and one more send to the id in line behind it
        pcA.on = false
        val a = App(this)
        a.send(pcA.target, "a1")
        until("waits") { a.runs.state.value?.phase == Phase.WaitingForPc }
        a.runs.handOver()
        idle(a)
        val byName = UploadTarget.of(DeviceKey(null, "Home PC"), Device.PC)
        val run = a.send(byName, "a2", "a3")
        until("waits by name") { a.queues.read().size == 2 }
        val nameFile = File(tmp.root, QueueFiles.fileName(QueueFiles.fileKey(byName.key)))
        assertTrue(nameFile.exists())
        pcA.on = true
        until("the file has moved") { !nameFile.exists() }
        assertEquals("its key is the id now", pcA.key, a.run(run)!!.target.key)
        assertEquals(1, a.queues.read().size)
        idle(a)
        has(pcA, "a1", "a2", "a3")
        nothingLeft()
    }

    @Test fun aSendInLineForTheIdJoinsTheNameThatBecameIt() = runTest {
        val a = App(this)
        val one = a.send(UploadTarget.of(DeviceKey(null, "Home PC"), Device.PC), "a1", "a2", "a3")
        a.send(pcA.target, "a4") // before the first answer nobody knows that it is the same PC
        assertEquals(2, a.runs.runs.value.size)
        idle(a)
        has(pcA, "a1", "a2", "a3", "a4")
        assertEquals(listOf(one), a.runs.runs.value.map { it.id })
        nothingLeft()
    }

    @Test fun aNameIsNotMixedWithTheIdOfAnotherPcOfThatName() = runTest {
        val a = App(this)
        val twin = Dev("dddddddddddddddd", "Home PC", Device.PC, "10.0.0.9")
        a.send(UploadTarget.of(DeviceKey(null, "Home PC"), Device.PC), "n1", "n2")
        a.send(twin.target, "t1")
        delay(20_000)
        has(pcA, "n1", "n2")
        assertFalse("t1" in pcA.has)
        assertEquals(listOf("t1"), a.waiting(twin))
    }

    @Test fun twoWaitingQueuesOneCancelledTheOtherIsSent() = runTest {
        pcA.on = false
        pcC.on = false
        val a = App(this)
        a.runs.addItems(listOf(a.item("a1", shared = true)), pcA.target)
        until("waits for A") { a.runs.state.value?.phase == Phase.WaitingForPc }
        a.runs.addItems(listOf(a.item("c1", shared = true)), pcC.target)
        until("both wait", 120_000) { a.run(2)?.engine?.phase == Phase.WaitingForPc && a.queues.read().size == 2 }
        a.runs.handOver()
        idle(a)
        assertEquals(setOf(pcA.id, pcC.id), a.queues.read().keys)
        assertEquals("both copies are there", 2, File(tmp.root, "pending").list()!!.size)
        a.runs.cancelQueue(pcA.key)
        assertEquals(setOf(pcC.id), a.queues.read().keys)
        assertEquals("only A's copy went", 1, File(tmp.root, "pending").list()!!.size)
        assertEquals("the check goes on for C", 0, a.checksEnded)
        for (d in listOf(pcA, pcC)) d.on = true
        a.kill()
        val b = App(this)
        assertEquals(0, b.queues.sweepOrphans())
        assertFalse(b.runs.resumeQueue(pcA.key, "worker"))
        assertTrue(b.runs.resumeQueue(pcC.key, "worker"))
        idle(b)
        has(pcA)
        has(pcC, "c1")
        assertEquals(1, b.checksEnded)
        nothingLeft()
    }

    @Test fun twoWaitingQueuesOneFinishedTheOtherIsStillChecked() = runTest {
        pcA.on = false
        pcC.on = false
        val a = App(this)
        a.send(pcA.target, "a1")
        until("waits for A") { a.runs.state.value?.phase == Phase.WaitingForPc }
        a.send(pcC.target, "c1")
        until("C waits", 120_000) { a.run(2)?.engine?.phase == Phase.WaitingForPc }
        a.runs.handOver()
        idle(a)
        pcA.on = true
        assertTrue(a.runs.resumeQueue(pcA.key, "worker"))
        idle(a)
        has(pcA, "a1")
        assertEquals(0, a.checksEnded)
        assertEquals(listOf("c1"), a.waiting(pcC))
        pcC.on = true
        assertTrue(a.runs.resumeQueue(pcC.key, "worker"))
        idle(a)
        has(pcC, "c1")
        assertEquals(1, a.checksEnded)
    }

    @Test fun theServiceIsStoppedNothingInLineIsLost() = runTest {
        val a = App(this)
        val one = a.send(pcA.target, "a1", "a2", "a3", "a4")
        a.send(pcC.target, "c1")
        val b = a.send(phoneB.target, "b1")
        until("A gets files") { pcA.has.isNotEmpty() }
        a.runs.endLine()
        a.runs.handOver()
        assertTrue(a.runs.saveQueue())
        idle(a)
        assertEquals("nothing started", emptyMap<String, String>(), pcC.has + phoneB.has)
        assertEquals(Phase.Queued, a.run(one)!!.engine!!.phase)
        assertEquals(setOf(pcA.id, pcC.id), a.queues.read().keys)
        assertEquals(ItemStatus.NotSent(StopReason.TimeLimit), a.run(b)!!.engine!!.items.single().status)
        a.runs.retry(b)
        idle(a)
        assertTrue(a.runs.resumeQueues(a.queues.read().keys.toList(), "app"))
        idle(a)
        has(pcA, "a1", "a2", "a3", "a4")
        has(pcC, "c1")
        has(phoneB, "b1")
        nothingLeft()
    }

    @Test fun theFirstPcThatAnswersIsThePcOfAnUnknownSend() = runTest {
        chosen = pcOld
        val a = App(this)
        a.send(UploadTarget.of(DeviceKey(null, ""), Device.PC), "u1")
        idle(a)
        has(pcOld, "u1")
        assertNotNull(a.runs.runs.value.single().target.key.name)
        nothingLeft()
    }

    @Test fun theCopiesOfAFinishedRunStayForItsRetryAndGoWithItsDone() = runTest {
        pcA.on = false
        val first = App(this)
        first.runs.addItems(listOf(first.item("a1", shared = true), first.item("a2", shared = true)), pcA.target)
        until("both are copied") { first.queues.store(pcA.key).read()?.items?.all { it.isCopy } == true }
        first.kill()
        pcA.on = true
        pcA.fails = "a1"
        val a = App(this) // only the copies can be read now
        fun copies() = File(tmp.root, "pending").list()!!.size
        a.runs.resumeQueue(pcA.key, "app")
        idle(a)
        has(pcA, "a2")
        val old = a.runs.runs.value.single().id
        a.send(pcA.target, "a3") // a new run to the same PC doesn't take them away
        idle(a)
        assertEquals(1, copies())
        a.runs.retry(old)
        idle(a)
        assertEquals("failed again", 1, copies())
        pcA.fails = null
        a.runs.retry(old)
        idle(a)
        has(pcA, "a1", "a2", "a3")
        assertEquals(0, copies())
        pcC.fails = "c1"
        val c = a.runs.addItems(listOf(a.item("c1", shared = true)), pcC.target).also { a.send(pcA.target, "a4") }
        idle(a)
        a.runs.done(c)
        nothingLeft()
    }

    /**
     * The rules hold in whatever order things happen: sends to three devices that come and go, Cancel, Retry, Done, checks, the
     * service stopped, the process ended. Nothing ever reaches a device it wasn't sent to or comes twice (the devices check that
     * themselves), and in the end every file that wasn't cancelled is there; a phone's files may be lost only with the process.
     */
    @Test fun inAnyOrderNothingIsMixedLostOrSentTwice() {
        for (seed in 1..60) runTest { steps(kotlin.random.Random(seed), "seed $seed") }
    }

    private suspend fun TestScope.steps(r: kotlin.random.Random, what: String) {
        tmp.root.listFiles()!!.forEach { it.deleteRecursively() }
        waits = null
        val devs = listOf(pcA, phoneB, pcC)
        devs.forEach { it.has.clear(); it.on = true }
        val sent = LinkedHashMap<String, Dev>()
        val excused = HashSet<String>()
        fun names(run: Run) = run.engine?.items.orEmpty().map { it.name }
        fun waiting(a: App, run: Run) = run.queue?.let { q -> a.queues.store(q).read()?.items?.map { it.name } }.orEmpty()
        var a = App(this)
        repeat(40) { n ->
            val runs = a.runs.runs.value
            when (r.nextInt(12)) {
                in 0..3 -> {
                    val d = devs.random(r)
                    val names = (0..r.nextInt(3)).map { "${d.name.first()}$n-$it" }
                    names.forEach { sent[it] = d }
                    // sometimes the PC's id isn't known yet
                    val to = if (d.type == Device.PC && r.nextInt(5) == 0) UploadTarget.of(DeviceKey(null, d.name), Device.PC) else d.target
                    a.runs.addItems(names.map { a.item(it, shared = r.nextBoolean()) }, to)
                }
                4, 5 -> devs.random(r).run { on = !on }
                6 -> runs.filter { it.state != RunState.Finished }.randomOrNull(r)?.let { x ->
                    // what is cancelled may be there or not; nobody can say what a run in line without a file holds, so all of its device
                    excused += if (x.target.type == Device.PHONE) sent.filterValues { it === phoneB }.keys else names(x) + waiting(a, x)
                    a.runs.cancel(x.id)
                }
                7 -> runs.filter { it.state == RunState.Finished }.randomOrNull(r)?.let { a.runs.retry(it.id) }
                8 -> runs.filter { it.state == RunState.Finished }.randomOrNull(r)?.let { x ->
                    excused += x.engine!!.items.filter { it.status is ItemStatus.Failed || it.status is ItemStatus.NotSent && x.engine!!.phase != Phase.Queued }.map { it.name }
                    a.runs.done(x.id)
                }
                9 -> a.runs.resumeQueues(a.queues.read().keys.toList(), "worker")
                10 -> if (r.nextInt(3) == 0) {
                    a.runs.endLine()
                    a.runs.handOver()
                    a.runs.saveQueue()
                }
                11 -> if (r.nextInt(3) == 0) {
                    delay(50) // a shared file is copied in this time
                    a.kill()
                    excused += sent.filterValues { it === phoneB }.keys
                    a.queues.read().values.flatMap { it.items }.filter { it.ref.startsWith(QueueItem.URI) }.mapTo(excused) { it.name }
                    a = App(this)
                    a.queues.sweepOrphans()
                    a.queues.takeOver("your PC", 0)
                }
            }
            chosen = listOf(pcA, pcC).random(r)
            delay(r.nextLong(0, 4_000) * (1 + r.nextInt(2) * r.nextInt(30)))
        }
        devs.forEach { it.on = true }
        repeat(4) {
            until("$what: everything ends", 30 * 60_000) { !a.runs.busy }
            delay(1_000)
            a.runs.resumeQueues(a.queues.read().keys.toList(), "worker")
            for (x in a.runs.runs.value) if (x.state == RunState.Finished) a.runs.retry(x.id)
        }
        until("$what: the rest", 30 * 60_000) { !a.runs.busy }
        for ((name, d) in sent) {
            for (o in devs) if (o !== d) assertFalse("$what: $name reached ${o.name}, not ${d.name}", name in o.has)
            if (name !in excused) assertEquals("$what: $name", "content of $name", d.has[name])
        }
        assertTrue("$what: a queue is left ${a.queues.read()}", a.queues.read().isEmpty())
        a.runs.runs.value.forEach { a.runs.done(it.id) }
        assertEquals(what, 0, a.queues.sweepOrphans())
        a.kill()
    }
}
