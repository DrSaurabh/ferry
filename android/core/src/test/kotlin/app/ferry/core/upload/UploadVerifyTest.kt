package app.ferry.core.upload

import app.ferry.core.Clock
import app.ferry.core.net.FerryException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/** 2.2 S2 (design §7.2): `422 hash_mismatch` → the item is sent once more; a second mismatch → Failed(NotIntact). */
@OptIn(ExperimentalCoroutinesApi::class)
class UploadVerifyTest {
    private val ids = AtomicLong()
    private fun item(name: String, size: Long = 100_000) =
        UploadItem(ids.incrementAndGet(), FakeSource(size, name), name, size, 1_600_000_000_000L, true)

    private class Env(scope: TestScope) {
        val clock = Clock { scope.testScheduler.currentTime }
        val fake = FakeApi(clock)
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val engine = UploadEngine(
            scope.backgroundScope, { fake }, { null }, clock, EngineConfig(),
            event = { name, kv -> events += name + " " + kv.joinToString(" ") { "${it.first}=${it.second}" } },
            target = app.ferry.core.ANY_PC,
        )
        fun status(name: String) = engine.state.value.items.first { it.name == name }.status
    }

    /** Answers like a 2.2 PC: `verified` true; the first [mismatches] attempts of every item → 422. */
    private fun Env.pc22(mismatches: Int) {
        fake.hook = { attempt, item, progress ->
            val r = transfer(item, progress)
            if (attempt <= mismatches) {
                onPc.remove(item.name)
                throw FerryException.HashMismatch()
            }
            r.copy(verified = true)
        }
    }

    @Test
    fun verifiedFirstTime() = runTest {
        val env = Env(this)
        env.pc22(0)
        env.engine.add(listOf(item("a.jpg")))
        env.engine.awaitFinished()
        assertTrue(env.status("a.jpg") is ItemStatus.Saved)
        assertEquals(listOf("verify dir=up result=ok size=100000"), env.events.toList())
        assertEquals(1, env.fake.uploadCalls.get())
    }

    @Test
    fun oneMismatchIsRetriedOnce() = runTest {
        val env = Env(this)
        env.pc22(1)
        env.engine.add(listOf(item("b.jpg")))
        env.engine.awaitFinished()
        assertTrue(env.status("b.jpg") is ItemStatus.Saved)
        assertEquals(2, env.fake.uploadCalls.get())
        assertEquals(
            listOf("verify dir=up result=mismatch size=100000 name=b.jpg", "verify dir=up result=retry_ok size=100000"),
            env.events.toList(),
        )
    }

    @Test
    fun twoMismatchesFailNotIntact() = runTest {
        val env = Env(this)
        env.pc22(5)
        env.engine.add(listOf(item("c.jpg"), item("d.jpg")))
        val s = env.engine.awaitFinished()
        assertEquals(ItemStatus.Failed(FailReason.NotIntact), env.status("c.jpg"))
        assertEquals(ItemStatus.Failed(FailReason.NotIntact), env.status("d.jpg"))
        assertEquals(4, env.fake.uploadCalls.get())
        assertEquals(2, s.failed)
        assertEquals(2, env.events.count { it.startsWith("verify dir=up result=mismatch") && "name=c.jpg" in it })
        assertTrue(env.events.contains("verify dir=up result=failed size=100000 name=c.jpg"))
        assertTrue(env.fake.onPc.isEmpty())
    }

    @Test
    fun retryAfterNotIntactGetsAFreshTry() = runTest {
        val env = Env(this)
        env.pc22(2)
        env.engine.add(listOf(item("e.jpg")))
        env.engine.awaitFinished()
        assertEquals(ItemStatus.Failed(FailReason.NotIntact), env.status("e.jpg"))
        env.engine.retry()
        env.engine.awaitFinished()
        assertTrue(env.status("e.jpg") is ItemStatus.Saved)
    }

    /** M223: a 2.1 PC answers without `verified`: plain Saved, no verify line. */
    @Test
    fun oldPcNoVerifyLine() = runTest {
        val env = Env(this)
        env.engine.add(listOf(item("f.jpg")))
        env.engine.awaitFinished()
        assertTrue(env.status("f.jpg") is ItemStatus.Saved)
        assertTrue(env.events.isEmpty())
    }
}
