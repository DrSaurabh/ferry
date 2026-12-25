package app.ferry.core.upload

import app.ferry.core.Clock
import app.ferry.core.HostPort
import app.ferry.core.device.DeviceKey
import app.ferry.core.fs.FsLoc
import app.ferry.core.model.UploadReply
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/** 2.3 Ph45 (rule 0, design §1.7, §2.5): an engine is for one device, in virtual time. */
class UploadTargetTest {
    private val a = "aaaaaaaaaaaaaaaa"
    private val b = "bbbbbbbbbbbbbbbb"
    private val ids = AtomicLong()
    private val min = 60_000L

    private fun item(name: String, size: Long = 100_000) =
        UploadItem(ids.incrementAndGet(), FakeSource(size, name), name, size, 1_600_000_000_000L)

    private inner class Env(scope: TestScope, val target: UploadTarget, config: EngineConfig = EngineConfig()) {
        val clock = Clock { scope.testScheduler.currentTime }
        val fake = device(a, "Mia's phone", "10.0.0.9")
        var api: FerryApi? = fake
        var found: FerryApi? = null
        var looked = 0
        val events = mutableListOf<String>()
        val engine = UploadEngine(scope.backgroundScope, { api }, { looked++; found }, clock, config,
            log = { println("[${clock.nowMs()}] $it") }, target = target,
            event = { n, kv -> events += n + kv.joinToString("") { " ${it.first}=${it.second}" } })

        fun device(id: String?, name: String, host: String, type: String = "phone") =
            FakeApi(clock, HostPort(host)).also { it.id = id; it.name = name; it.type = type }

        fun statuses(): Map<String, ItemStatus> = engine.state.value.items.associate { it.name to it.status }
    }

    private val phone = UploadTarget.of(DeviceKey(a, "Mia's phone"), "phone")

    @Test fun theLimitsOfTheKinds() {
        assertEquals(UploadTarget(phone.key, "pc", 30 * min, true), UploadTarget.of(phone.key, "pc"))
        for (t in listOf("phone", "tv")) assertEquals(UploadTarget(phone.key, t, 10 * min, false), UploadTarget.of(phone.key, t))
    }

    @Test fun itsNameIsKnownBeforeItAnswers() = runTest {
        val e = Env(this, phone)
        assertEquals("Mia's phone", e.engine.state.value.pcName)
        assertEquals("phone", e.engine.state.value.deviceType)
    }

    @Test fun anotherDeviceAtTheAddressGetsNothing() = runTest {
        val e = Env(this, phone)
        e.fake.id = b // the same address, the same name
        e.engine.add(listOf(item("a.jpg"), item("b.jpg")))
        e.engine.state.first { it.phase == Phase.WaitingForPc }
        assertEquals("looked for the right one at once", 1, e.looked)
        delay(2 * min)
        assertEquals(0, e.fake.uploadCalls.get())
        assertEquals("not even their names", 0, e.fake.checkCalls.get())
        val right = e.device(a, "Mia's phone", "10.0.0.44")
        e.found = right
        val s = e.engine.awaitFinished()
        assertEquals(2, s.saved)
        assertEquals(2, right.onPc.size)
        assertEquals(0, e.fake.onPc.size)
        assertEquals("said once, by four characters", 1, e.events.count { it == "device event=wrong_device id=aaaa type=phone" })
        assertFalse(e.events.any { a in it })
    }

    @Test fun afterALostConnectionTheAddressMayBelongToAnother() = runTest {
        val e = Env(this, phone)
        e.fake.hook = { attempt, it, p ->
            if (it.name == "b.jpg" && attempt == 1) {
                id = b // the phone left, and another one got its address
                throw FerryException.ConnectionLost(false, 0, java.io.IOException("reset"))
            }
            transfer(it, p)
        }
        e.engine.add(listOf(item("a.jpg"), item("b.jpg"), item("c.jpg")))
        e.engine.state.first { it.phase == Phase.WaitingForPc }
        delay(min)
        val calls = e.fake.uploadCalls.get()
        delay(min)
        assertEquals(calls, e.fake.uploadCalls.get())
        e.fake.id = a
        assertEquals(3, e.engine.awaitFinished().saved)
    }

    @Test fun theDefaultPcChangedWhileSending() = runTest { // the app's own connection goes elsewhere: this run doesn't
        val e = Env(this, UploadTarget.of(DeviceKey(a, "Home PC"), "pc"))
        val other = e.device(b, "Office PC", "10.0.0.50", "pc")
        e.fake.hook = { attempt, it, p ->
            if (it.name == "a.jpg" && attempt == 1) {
                e.api = other
                reachable = false
                throw FerryException.ConnectionLost(false, 0, java.io.IOException("gone"))
            }
            transfer(it, p)
        }
        e.fake.type = "pc"
        e.engine.add(listOf(item("a.jpg"), item("b.jpg")))
        delay(5 * min)
        assertEquals(0, other.uploadCalls.get() + other.checkCalls.get())
        e.fake.reachable = true
        assertEquals(2, e.engine.awaitFinished().saved)
        assertEquals(0, other.uploadCalls.get())
    }

    @Test fun aNameGetsItsIdFromTheFirstAnswer() = runTest {
        val e = Env(this, UploadTarget.of(DeviceKey(null, "HOME"), "pc"))
        e.fake.type = "pc"
        e.fake.name = "HOME"
        e.engine.add(listOf(item("a.jpg")))
        assertEquals(1, e.engine.awaitFinished().saved)
        assertEquals(DeviceKey(a, "HOME"), e.engine.device)
        // from now on the id counts, not the name
        e.fake.id = b
        e.engine.add(listOf(item("b.jpg")))
        e.engine.state.first { it.phase == Phase.WaitingForPc }
        assertEquals(1, e.fake.uploadCalls.get())
        e.engine.cancel()
        assertEquals(1, e.engine.awaitFinished().cancelled)
    }

    @Test fun aNameIsNotAnotherNameAndNotAPhone() = runTest {
        for ((name, type) in listOf("OTHER" to "pc", "HOME" to "phone")) {
            val e = Env(this, UploadTarget.of(DeviceKey(null, "HOME"), "pc"))
            e.fake.name = name
            e.fake.type = type
            e.engine.add(listOf(item("a.jpg")))
            e.engine.state.first { it.phase == Phase.WaitingForPc }
            delay(min)
            assertEquals("$name $type", 0, e.fake.uploadCalls.get())
            e.engine.cancel()
            e.engine.awaitFinished()
        }
    }

    @Test fun refusedAsTheWrongDeviceItWaits() = runTest { // 409 wrong_device although `info` looked right
        val e = Env(this, phone)
        e.fake.hook = { attempt, it, p -> if (attempt == 1) throw FerryException.WrongDevice() else transfer(it, p) }
        e.engine.add(listOf(item("a.jpg")))
        val s = e.engine.awaitFinished()
        assertEquals(1, s.saved)
        assertTrue("device event=wrong_device id=aaaa type=phone" in e.events)
    }

    // ------------------------------------------------------------------ 503 is not a failure

    @Test fun busyIsTriedAgain() = runTest {
        val e = Env(this, phone)
        e.fake.hook = { attempt, it, p -> if (attempt <= 4) { delay(10); throw FerryException.Busy() } else transfer(it, p) }
        e.engine.add(listOf(item("a.jpg"), item("b.jpg"), item("c.jpg")))
        val s = e.engine.awaitFinished()
        assertEquals(3, s.saved)
        assertEquals(0, s.failed)
        val t = testScheduler.currentTime
        assertTrue("about 5 s between the tries: $t", t in 25_000L..50_000L)
    }

    @Test fun busyForGoodEndsAfterTheLimit() = runTest {
        val e = Env(this, phone)
        e.fake.hook = { _, _, _ -> delay(10); throw FerryException.Busy() }
        e.engine.add(listOf(item("a.jpg"), item("b.jpg"), item("c.jpg")))
        val s = e.engine.awaitFinished()
        assertEquals(StopReason.PcNotFound, s.stop)
        assertEquals(3, s.notSent)
        assertTrue(testScheduler.currentTime in 10 * min..11 * min)
    }

    @Test fun busyBesideALongFileIsFine() = runTest { // the other upload of this run takes longer than the limit
        val e = Env(this, phone)
        e.fake.bytesPerMs = 100
        e.fake.hook = { _, it, p -> if (it.name != "long.mp4" && onPc.isEmpty()) { delay(10); throw FerryException.Busy() } else transfer(it, p) }
        e.engine.add(listOf(item("long.mp4", 90_000_000), item("b.jpg")))
        val s = e.engine.awaitFinished()
        assertTrue("${testScheduler.currentTime}", testScheduler.currentTime > 12 * min)
        assertEquals(2, s.saved)
        assertNull(s.stop)
    }

    @Test fun cancelDoesNotWaitForTheNextTry() = runTest {
        val e = Env(this, phone, EngineConfig(busyRetryMs = 60 * min))
        e.fake.hook = { _, _, _ -> delay(10); throw FerryException.Busy() }
        e.engine.add(listOf(item("a.jpg")))
        delay(1_000)
        e.engine.cancel()
        assertEquals(1, e.engine.awaitFinished().cancelled)
        assertTrue(testScheduler.currentTime < 5_000)
    }

    @Test fun closedCountsAsGone() = runTest {
        val e = Env(this, phone)
        e.fake.hook = { _, it, p ->
            if (onPc.size == 2) {
                infoError = { FerryException.Closed() }
                throw FerryException.Closed()
            }
            transfer(it, p)
        }
        e.engine.add((1..6).map { item("$it.jpg") })
        e.engine.state.first { it.phase == Phase.WaitingForPc }
        assertTrue("device event=gone id=aaaa type=phone in_use=yes" in e.events)
        delay(5 * min)
        assertEquals(0, e.statuses().values.count { it is ItemStatus.Failed })
        e.fake.hook = null
        e.fake.infoError = null // opened again
        val s = e.engine.awaitFinished()
        assertEquals(6, s.saved)
        assertNull(s.stop)
    }

    @Test fun closedForGoodSaysSo() = runTest {
        val e = Env(this, phone)
        e.fake.infoError = { FerryException.Closed() }
        e.engine.add(listOf(item("a.jpg")))
        delay(min)
        e.fake.infoError = null
        e.fake.reachable = false // and later its server is gone altogether
        val s = e.engine.awaitFinished()
        assertEquals(StopReason.Closed, s.stop)
        assertEquals(Phase.Finished, e.engine.state.value.phase)
        assertTrue(testScheduler.currentTime in 10 * min..10 * min + 10_000)
    }

    @Test fun closedForNewFilesWhileInfoStillAnswers() = runTest { // must not go on for ever
        val e = Env(this, phone)
        e.fake.hook = { _, _, _ -> throw FerryException.Closed() }
        e.engine.add(listOf(item("a.jpg")))
        val s = e.engine.awaitFinished()
        assertEquals(StopReason.Closed, s.stop)
        assertTrue("${testScheduler.currentTime}", testScheduler.currentTime in 10 * min..11 * min)
    }

    @Test fun awayTooLongEndsWithoutAQueue() = runTest {
        val e = Env(this, phone)
        e.fake.reachable = false
        e.engine.add(listOf(item("a.jpg"), item("b.jpg")))
        val s = e.engine.awaitFinished()
        assertEquals(StopReason.PcNotFound, s.stop)
        assertEquals(Phase.Finished, e.engine.state.value.phase)
        assertEquals(0, e.engine.handedOverItems().size)
        assertTrue(testScheduler.currentTime in 10 * min..10 * min + 10_000)
        e.fake.reachable = true
        e.engine.retry()
        assertEquals(2, e.engine.awaitFinished().saved)
    }

    // ------------------------------------------------------------------ making room for the next run

    @Test fun parkedTwiceAndEndedAfterTenMinutesInAll() = runTest {
        val e = Env(this, phone)
        e.fake.reachable = false
        e.engine.park() // nothing runs: nothing happens
        e.engine.add(listOf(item("a.jpg"), item("b.jpg")))
        e.engine.state.first { it.phase == Phase.WaitingForPc }
        for (i in 1..2) {
            delay(4 * min)
            e.engine.park()
            assertFalse("room for the next one", e.engine.isRunning)
            e.engine.park()
            delay(1_000)
            val asked = e.fake.infoCalls.get()
            delay(60 * min) // the time of the others doesn't count
            assertEquals("a parked run looks for nobody", asked, e.fake.infoCalls.get())
            assertEquals(Phase.WaitingForPc, e.engine.state.value.phase)
            e.engine.resume()
            e.engine.resume()
            assertTrue(e.engine.isRunning)
        }
        val from = testScheduler.currentTime
        val s = e.engine.awaitFinished()
        assertEquals(StopReason.PcNotFound, s.stop)
        val rest = testScheduler.currentTime - from
        assertTrue("2 of 10 minutes were left: $rest", rest in 2 * min - 10_000..2 * min + 10_000)
    }

    @Test fun aParkedRunFindsItsDeviceAtOnceAndKeepsWhatCameIn() = runTest {
        val e = Env(this, phone)
        e.fake.reachable = false
        e.engine.add(listOf(item("a.jpg")))
        e.engine.state.first { it.phase == Phase.WaitingForPc }
        delay(9 * min + 50_000)
        e.engine.park()
        e.engine.add(listOf(item("b.jpg")))
        delay(20 * min)
        e.found = e.device(a, "Mia's phone", "10.0.0.77")
        val from = testScheduler.currentTime
        e.engine.resume()
        assertEquals(2, e.engine.awaitFinished().saved)
        assertTrue(testScheduler.currentTime - from < 5_000)
    }

    @Test fun cancelEndsAParkedRun() = runTest {
        val e = Env(this, phone)
        e.fake.reachable = false
        e.engine.add(listOf(item("a.jpg")))
        e.engine.state.first { it.phase == Phase.WaitingForPc }
        e.engine.park()
        e.engine.cancel()
        assertEquals(1, e.engine.awaitFinished().cancelled)
        e.engine.resume()
        assertFalse(e.engine.isRunning)
    }

    @Test fun aSendingRunIsNotParked() = runTest {
        val e = Env(this, phone)
        e.engine.add(listOf(item("a.jpg", 10_000_000)))
        e.engine.state.first { it.phase == Phase.Sending }
        e.engine.park()
        assertTrue(e.engine.isRunning)
        assertEquals(1, e.engine.awaitFinished().saved)
    }

    // ------------------------------------------------------------------ what the answers say

    @Test fun whereItLiesAndWhatIsMissing() = runTest {
        val e = Env(this, phone)
        val loc = FsLoc("inbox", listOf("a.jpg"))
        e.fake.hook = { _, it, _ ->
            when (it.name) {
                "a.jpg" -> UploadReply("saved", it.name, it.size, verified = true, loc = loc, dateKept = true)
                "b.jpg" -> UploadReply("saved", it.name, it.size, verified = true, dateKept = false)
                "c.jpg" -> UploadReply("skipped", it.name, it.size, loc = loc, dateKept = false)
                "d.jpg" -> throw FerryException.NoAccess()
                else -> throw FerryException.Http(413, "too big")
            }
        }
        e.engine.add(listOf("a", "b", "c", "d", "e").map { item("$it.jpg") })
        val s = e.engine.awaitFinished()
        val st = e.statuses()
        assertEquals(loc, (st["a.jpg"] as ItemStatus.Saved).loc)
        assertTrue((st["a.jpg"] as ItemStatus.Saved).verified)
        assertNull((st["b.jpg"] as ItemStatus.Saved).loc)
        assertEquals(loc, (st["c.jpg"] as ItemStatus.AlreadyOnPc).loc)
        assertEquals(FailReason.NoAccess, (st["d.jpg"] as ItemStatus.Failed).reason)
        assertEquals(FailReason.TooBig, (st["e.jpg"] as ItemStatus.Failed).reason)
        assertEquals(1, s.savedWithoutDate)
        assertEquals(ItemStatus.Saved("a.jpg", false), st["a.jpg"])
    }
}
