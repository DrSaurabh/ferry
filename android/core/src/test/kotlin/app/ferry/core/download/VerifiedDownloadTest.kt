package app.ferry.core.download

import app.ferry.core.Clock
import app.ferry.core.model.OutFile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import kotlin.random.Random

/**
 * 2.2 (S2, design §7.2, M209): PC → phone downloads are kept only when the PC's SHA-256 matches the bytes written
 * (plan §1 S2: mismatch → retry → failed; changed-file text; timeout = not kept; 2.1 PC = kept unverified).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VerifiedDownloadTest {
    private class Env(scope: TestScope, limitMs: Long = 120_000) {
        val clock = Clock { scope.testScheduler.currentTime }
        val bytes = HashMap<String, ByteArray>()
        val fake = FakeDownloadApi { url -> bytes.getValue(url) }
        val sinkEvents: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val lines: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val sinks = mutableListOf<RecordingSink>()
        val queue = DownloadQueue(
            scope.backgroundScope, { fake }, { null }, clock,
            log = { println("[${clock.nowMs()}] $it") },
            event = { name, kv -> lines += (listOf(name) + kv.map { "${it.first}=${it.second}" }).joinToString(" ") },
            hashLimitMs = { limitMs },
        )

        fun file(id: Int, name: String, size: Int = 200_000, mtime: Long? = 1_700_000_000_000): OutFile {
            val url = "/api/v1/outbox/$id/$name"
            bytes[url] = Random(id).nextBytes(size)
            return OutFile(id, name, size.toLong(), mtime = mtime, url = url)
        }

        fun good(f: OutFile) = HashAnswer(sha(bytes.getValue(f.url)), f.size, f.mtime!! * 1_000_000 + 123)

        val factory: (OutFile) -> DownloadSink = { f ->
            val n = sinks.count { it.label.startsWith(f.name + "#") } + 1
            RecordingSink("${f.name}#$n", sinkEvents).also { sinks += it }
        }

        suspend fun awaitEnd(id: Int): DownloadStatus? = queue.state.first {
            val s = it[id]
            s is DownloadStatus.Done || s is DownloadStatus.Failed || s is DownloadStatus.Cancelled
        }[id]
    }

    @Test
    fun matchingHashIsKept() = runTest {
        val env = Env(this)
        val f = env.file(1, "a.jpg")
        env.fake.hash = { env.good(f) }
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Done("saved-a.jpg#1", "uri-a.jpg#1"), env.awaitEnd(1))
        assertArrayEquals(env.bytes.getValue(f.url), env.sinks.single().data.toByteArray())
        assertEquals(listOf("a.jpg#1:open", "a.jpg#1:close", "a.jpg#1:commit"), env.sinkEvents)
        assertEquals(listOf("verify dir=down result=ok size=200000"), env.lines)
    }

    @Test
    fun mismatchIsDownloadedOnceMoreThenKept() = runTest {
        val env = Env(this)
        val f = env.file(1, "b.mp4")
        var n = 0
        env.fake.hash = { if (n++ == 0) env.good(f).copy(sha256 = "0".repeat(64)) else env.good(f) }
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Done("saved-b.mp4#2", "uri-b.mp4#2"), env.awaitEnd(1))
        val (first, second) = env.sinks
        assertTrue(first.aborted)
        assertFalse(first.committed)
        assertTrue(second.committed)
        assertEquals(2, env.fake.calls.get())
        assertEquals(listOf("verify dir=down result=mismatch size=200000 name=b.mp4", "verify dir=down result=retry_ok size=200000"), env.lines)
    }

    @Test
    fun twoMismatchesFailAndKeepNothing() = runTest {
        val env = Env(this)
        val f = env.file(1, "c.pdf")
        env.fake.hash = { env.good(f).copy(sha256 = "f".repeat(64)) }
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.NOT_INTACT), env.awaitEnd(1))
        assertEquals(2, env.sinks.size)
        assertTrue(env.sinks.all { it.aborted && !it.committed })
        assertEquals(
            listOf(
                "verify dir=down result=mismatch size=200000 name=c.pdf",
                "verify dir=down result=mismatch size=200000 name=c.pdf",
                "verify dir=down result=failed size=200000 name=c.pdf",
            ),
            env.lines,
        )
    }

    @Test
    fun fileChangedOnThePcSaysSoAndKeepsNothing() = runTest {
        val env = Env(this)
        val f = env.file(1, "d.txt")
        env.fake.hash = { HashAnswer("1".repeat(64), f.size + 5, f.mtime!! * 1_000_000 + 9_000_000_000) }
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.CHANGED_ON_PC), env.awaitEnd(1))
        assertTrue(env.sinks.single().aborted)
        assertEquals(1, env.fake.calls.get()) // not downloaded again
    }

    @Test
    fun noHashAnswerInTimeIsNotKept() = runTest {
        val env = Env(this, limitMs = 120_000)
        val f = env.file(1, "e.jpg")
        env.fake.hash = {
            delay(10_000)
            throw IOException("fake: no answer")
        }
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        env.queue.state.first { it[1] == DownloadStatus.Checking }
        val st = env.awaitEnd(1)
        assertEquals(DownloadStatus.Failed(DownloadFail.NOT_CHECKED), st)
        assertTrue(testScheduler.currentTime >= 120_000)
        assertTrue(env.sinks.single().aborted)
        assertFalse(env.sinks.single().committed)
        assertTrue(env.fake.hashCalls.get() > 1) // asked again after a failed ask
        assertEquals(listOf("verify dir=down result=failed size=200000 why=timeout"), env.lines)
    }

    @Test
    fun theFileGoneFromThePcEndsTheCheckAtOnce() = runTest {
        val env = Env(this)
        val f = env.file(1, "hash")
        env.fake.hash = { throw NoHashAnswer("HTTP 404") }
        env.queue.enqueue(f, FROM_OUTBOX, env.factory)
        assertEquals(DownloadStatus.Failed(DownloadFail.NOT_CHECKED), env.awaitEnd(1))
        assertTrue(testScheduler.currentTime < 10_000)
        assertEquals(1, env.fake.hashCalls.get())
    }

    @Test
    fun aPcWithoutHashCheckKeepsTheFileUnverifiedAsIn21() = runTest { // M223
        val env = Env(this)
        val f = env.file(1, "old.jpg")
        env.queue.enqueue(f, FROM_OUTBOX, env.factory) // fake.hash = null: a 2.1 PC
        assertEquals(DownloadStatus.Done("saved-old.jpg#1", "uri-old.jpg#1"), env.awaitEnd(1))
        assertTrue(env.lines.isEmpty())
    }

    @Test
    fun waitLimitGrowsWithSize() {
        assertEquals(120_000L, VerifiedDownload.waitLimitMs(10_000_000))
        // 2.3: 10 GB: the PC may read for 1030 s (HashWait), asked twice; 2.2 gave it 200 s
        assertEquals(2_065_000L, VerifiedDownload.waitLimitMs(10_000_000_000))
    }

    @Test
    fun hashingStreamHashesWhatIsWritten() {
        val out = ByteArrayOutputStream()
        val h = HashingStream(out)
        val b = Random(7).nextBytes(100_000)
        h.write(b, 0, 60_000)
        h.write(b[60_000].toInt())
        h.write(b, 60_001, b.size - 60_001)
        h.close()
        assertArrayEquals(b, out.toByteArray())
        assertEquals(sha(b), h.hex())
    }

    companion object {
        fun sha(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}
