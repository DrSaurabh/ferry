package app.ferry

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.core.HostPort
import app.ferry.core.upload.ItemMeta
import app.ferry.core.upload.ItemStatus
import app.ferry.delete.DeleteFlow.Step
import app.ferry.delete.DeleteFlow.Why
import app.ferry.delete.Keep
import app.ferry.media.PreparedItem
import app.ferry.media.SendCoordinator
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/**
 * 2.3 Ph52 (rule 0, clause 7; design §7): **Delete from this phone** with Android's real question and trash, on photos that belong
 * to another app (the shell pushed them to `Pictures/Del` and `Pictures/Many`), against a real PC (PC-X). What is in the trash is
 * always asked from MediaStore by the test itself.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DeleteOriginalsTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val h = DeleteHelpers

    @After fun tidy() = h.tidy()

    /** Each test has photos of its own: what an earlier one left in the trash doesn't matter. */
    private fun del(from: Int, n: Int): List<DeleteHelpers.Photo> {
        val names = (from until from + n).map { "del%04d.png".format(it) }
        SendHelpers.waitUntil("photos $from to ${from + n - 1}", 60_000) { h.photos("Del").map { it.name }.containsAll(names) }
        return h.photos("Del").filter { it.name in names }
    }

    /** What stays and why, Cancel, Back, Deny, Allow, Undo. With "All files access", which must not make Android skip its question. */
    @Test fun a_fewWithEveryAnswer() {
        SendHelpers.shell("appops set ${ctx.packageName} MANAGE_EXTERNAL_STORAGE allow")
        val p = del(0, 4)
        h.open().use { sc ->
            assertTrue(android.os.Environment.isExternalStorageManager())
            val all = h.prepare(p)
            // the third goes without its location, as "Send without location" does; a fifth is a copy that isn't in the gallery
            val less = SendCoordinator.withoutLocation(all.copy(needsLocationChoice = listOf(all.items[2].id)))
            val f = File(ctx.cacheDir, "shared-${System.currentTimeMillis()}.jpg").apply { writeBytes(ByteArray(5_000) { it.toByte() }) }
            val copy = PreparedItem(AppGraph.transfers.newId(), Uri.fromFile(f), f.name, f.length(), f.lastModified(), requireOriginal = false, meta = ItemMeta(shared = true))
            val run = h.send(sc, less.copy(items = less.items + copy))
            h.edit(p[3], with = del(9, 1)[0], folder = "Del")
            SendHelpers.settle()
            Shots.take("delete-done-screen")
            SendHelpers.waitText(ctx.getString(R.string.delete_line, run.target.key.name))

            h.tapDelete()
            val s = h.waitReady(2)
            assertEquals(mapOf(Keep.NoLocation to 1, Keep.Changed to 1, Keep.NotInGallery to 1), s.left)
            SendHelpers.waitText(ctx.resources.getQuantityString(R.plurals.delete_no_location, 1, 1))
            SendHelpers.settle()
            Shots.take("delete-confirm")
            SendHelpers.tap(ctx.getString(R.string.cancel))
            SendHelpers.waitUntil("Cancel closes it", 10_000) { h.flow.active.value == null }
            assertNull(h.flow.outcomes.value[run.id])

            h.tapDelete()
            h.waitReady(2)
            d.pressBack()
            SendHelpers.waitUntil("Back = Cancel", 10_000) { h.flow.active.value == null }
            assertEquals("still on the Done screen", Screen.Transfer, PhoneNav.screen(sc))
            assertTrue(h.inTrash(p).isEmpty())

            // ---- Android's question: Deny
            h.tapDelete()
            h.waitReady(2)
            h.tapMove(2)
            h.question(shot = "delete-question")
            assertTrue("nothing moves before the answer", h.inTrash(p).isEmpty())
            h.answer(allow = false)
            assertEquals(Why.Denied, h.waitOver(run).why)
            SendHelpers.waitText(ctx.getString(R.string.delete_nothing))
            assertTrue(h.inTrash(p).isEmpty())

            // ---- Allow
            h.tapDelete()
            h.waitReady(2)
            h.tapMove(2)
            h.question()
            h.answer(allow = true)
            val o = h.waitOver(run)
            assertEquals(2 to 0, o.moved to o.stays)
            assertEquals("these two and no other", setOf(p[0].id, p[1].id), h.inTrash(p))
            SendHelpers.waitText(ctx.resources.getQuantityString(R.plurals.delete_done, 2, 2))
            // the one that was changed is a candidate as before: only a check can tell
            assertEquals(listOf(p[3].id), h.flow.candidates(run.id, run.engine!!.items, AppGraph.transfers.refs(run.id), run.target).map { it.id })
            SendHelpers.settle()
            Shots.take("delete-moved")
            for (x in p.take(2)) assertTrue("the PC keeps its copy", onPc(x.name))

            // ---- Undo: Android asks again, and they are back as they were
            h.tapUndo(sc)
            h.question(shot = "delete-undo-question")
            h.answer(allow = true)
            assertEquals(2, h.waitOver(run).back)
            assertTrue(h.inTrash(p).isEmpty())
            val now = h.photos("Del").associateBy { it.id }
            for (x in p.take(2)) assertEquals("same name, date, size", listOf(x.name, x.modifiedS, x.size), now[x.id]!!.let { listOf(it.name, it.modifiedS, it.size) })
            SendHelpers.waitText(ctx.resources.getQuantityString(R.plurals.delete_back, 2, 2))
            SendHelpers.waitText(h.button)
        }
    }

    private fun onPc(name: String) = Probe.http.newCall(okhttp3.Request.Builder().url("http://${h.pcX}/api/v1/fs/hash?root=inbox&p=$name").build()).execute().use { it.code == 200 }

    /** The PC takes 3 s per file: a photo is edited after it was read, a PC file is changed before it is read, another one while the overlay is open. */
    @Test fun b_changedInBetweenOnBothSides() {
        val p = del(10, 5)
        h.open().use { sc ->
            val run = h.send(sc, h.prepare(p))
            h.pc("slow:3")
            h.pc("hashes") // counts from here
            h.tapDelete()
            SendHelpers.waitUntil("checking", 5_000) { h.step is Step.Checking }
            Thread.sleep(1_200)
            h.edit(p[0], with = del(9, 1)[0], folder = "Del")
            h.pc("change:${p[4].name}")
            assertTrue("the screen stays on", h.keepsScreenOn(sc))
            SendHelpers.waitText(ctx.getString(R.string.delete_checking, run.target.key.name))
            Shots.take("delete-check")
            val s = h.waitReady(3)
            assertEquals(mapOf(Keep.Changed to 2), s.left)
            assertTrue("read afresh", h.pc("hashes").contains("\"fresh\": 5"))
            assertFalse(h.keepsScreenOn(sc))

            // ---- the overlay is open: one PC file is edited, one photo as well
            h.pc("change:${p[1].name}")
            h.edit(p[2], with = del(9, 1)[0], folder = "Del")
            h.tapMove(3)
            h.question()
            h.answer(allow = true)
            val o = h.waitOver(run)
            assertEquals(1 to 2, o.moved to o.stays)
            assertEquals(setOf(p[3].id), h.inTrash(p))
            SendHelpers.waitText(ctx.resources.getQuantityString(R.plurals.delete_partly, 2, 1, 2))
            h.pc("slow:0")
        }
    }

    @Test fun c_cancelAndLeavingFerryEndTheCheck() {
        val p = del(16, 4)
        h.open().use { sc ->
            val run = h.send(sc, h.prepare(p))
            h.pc("slow:4")
            h.tapDelete()
            SendHelpers.waitText(ctx.getString(R.string.delete_checking, run.target.key.name))
            SendHelpers.tap(ctx.getString(R.string.cancel))
            SendHelpers.waitUntil("Cancel ends it", 10_000) { h.flow.active.value == null }
            assertNull(h.flow.outcomes.value[run.id])

            h.tapDelete()
            SendHelpers.waitUntil("checking", 5_000) { h.step is Step.Checking }
            d.pressHome()
            assertEquals(Why.Left, h.waitOver(run, 10_000).why)
            // back as the "finished" notification opens it: this Done screen, with the button
            ctx.startActivity(Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_TRANSFER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            SendHelpers.waitText(ctx.getString(R.string.delete_nothing))
            SendHelpers.waitText(h.button)
            Thread.sleep(5_000)
            assertNull("no question comes later", h.flow.active.value)
            assertTrue(h.inTrash(p).isEmpty())
            h.pc("slow:0")
        }
    }

    /** Missed the button: sent again they are "Already on the PC" and it is back (H244). The PC of the send is asked, whichever is chosen by then. */
    @Test fun d_alreadyThereAndAnotherPcChosen() {
        val p = del(20, 3)
        h.open().use { sc ->
            val first = h.send(sc, h.prepare(p))
            sc.onActivity { AppGraph.transfers.done(first.id) }
            val run = h.send(sc, h.prepare(p + p.take(1)))
            assertTrue(run.engine!!.items.all { it.status is ItemStatus.AlreadyOnPc })
            AppGraph.prefs.manual = HostPort.parse(SendHelpers.pcB)
            runBlocking { AppGraph.connection.relocate() }
            assertNotEquals(run.target.key.id, (AppGraph.connection.state.value as ConnectionState.Connected).key.id)
            h.pc("hashes")
            h.tapDelete()
            assertTrue("the double pick counts once", h.waitReady(3).left.isEmpty())
            assertTrue("PC-X was asked", h.pc("hashes").contains("\"fresh\": 3"))
            h.tapMove(3)
            h.question()
            assertTrue("and once more before the question", h.pc("hashes").contains("\"remembered\": 3"))
            h.answer(allow = true)
            assertEquals(3, h.waitOver(run).moved)
            assertEquals(p.map { it.id }.toSet(), h.inTrash(p))
        }
    }

    /** A PC that doesn't say where the file lies (2.2): no button. */
    @Test fun e_noButtonWithoutTheirPlace() {
        val p = del(24, 1)
        h.pc("noloc:1")
        try {
            h.open().use { sc ->
                val run = h.send(sc, h.prepare(p))
                assertNull((run.engine!!.items.single().status as ItemStatus.Saved).loc)
                SendHelpers.waitText(SendHelpers.doneTitle())
                SendHelpers.settle()
                assertFalse("no button without `loc`", SendHelpers.hasFresh(By.text(h.button)))
                // with it the very same send has one
                h.pc("noloc:0")
                sc.onActivity { AppGraph.transfers.done(run.id) }
                h.send(sc, h.prepare(p))
                SendHelpers.waitText(h.button)
            }
        } finally {
            h.pc("noloc:0")
        }
    }

    /** 1500: two questions, the second refused; the rest after another check; Undo asks twice, too. Not on API 36 (plan §4.2). */
    @Test fun f_fifteenHundred() {
        if (Build.VERSION.SDK_INT != 34) return
        val p = h.waitPhotos("Many", 1500)
        assertEquals(1500, p.size)
        h.open().use { sc ->
            val t0 = System.currentTimeMillis()
            fun lap(what: String) = Probe.record("delete_1500_ms", "$what ${System.currentTimeMillis() - t0}")
            val run = h.send(sc, h.prepare(p), timeoutMs = 240_000)
            lap("sent")
            h.tapDelete()
            assertEquals(2, h.waitReady(1500, 180_000).questions)
            SendHelpers.waitText(ctx.getString(R.string.delete_asks, 2))
            Shots.take("delete-confirm-1500")
            lap("checked")
            h.tapMove(1500)
            val said = h.question(120_000)
            assertTrue(said, said.contains("1000") || said.contains("1,000"))
            lap("first question")
            h.answer(allow = true)
            val more = h.question(120_000)
            assertTrue("the first group is in the trash before the second is asked for: $more", more.contains("500") && h.inTrash(p).size == 1000)
            h.answer(allow = false)
            val o = h.waitOver(run)
            assertEquals(listOf(Why.Denied, 1000, 500), listOf(o.why, o.moved, o.stays))
            SendHelpers.waitText(ctx.resources.getQuantityString(R.plurals.delete_partly, 500, 1000, 500))
            Shots.take("delete-partly")
            lap("first round")

            h.tapDelete()
            h.waitReady(500, 120_000)
            h.tapMove(500)
            h.question()
            h.answer(allow = true)
            assertEquals(1500, h.waitOver(run).moved)
            assertFalse("nothing is left for the button", SendHelpers.hasFresh(By.text(h.button)))
            assertEquals(1500, h.inTrash(p).size)
            lap("all moved")

            h.tapUndo(sc)
            h.question()
            h.answer(allow = true)
            h.question()
            h.answer(allow = true)
            assertEquals(1500, h.waitOver(run, 120_000).back)
            assertTrue(h.inTrash(p).isEmpty())
            assertEquals(1500, h.photos("Many").size)
            lap("all back")
        }
    }

    /** Last: PC-X goes off for good. Off before the last look, and off before the check. */
    @Test fun z_pcOff() {
        val p = del(26, 2)
        h.open().use { sc ->
            val run = h.send(sc, h.prepare(p))
            h.tapDelete()
            h.waitReady(2)
            runCatching { h.pc("off") }
            h.tapMove(2)
            assertEquals(Why.PcOff, h.waitOver(run, 90_000).why)
            SendHelpers.waitText(ctx.getString(R.string.delete_pc_off, run.target.key.name))
            SendHelpers.settle()
            Shots.take("delete-pc-off")
            h.tapDelete()
            assertEquals(Why.PcOff, h.waitOver(run, 90_000).why)
            assertTrue(h.inTrash(p).isEmpty())
            assertNotNull(SendHelpers.findText(h.button))
        }
    }
}
