package app.ferry

import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.SendDest
import app.ferry.core.device.DeviceKey
import app.ferry.core.queue.QueueFiles
import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueueRead
import app.ferry.core.queue.SendQueue
import app.ferry.core.queue.SendQueueCodec
import app.ferry.player.ResumeRule
import app.ferry.queue.QueueWaits
import app.ferry.queue.SendQueues
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 2.3 (Ph36, D§13): what 2.2.371 keeps on a phone or TV is still read by 2.3. The 2.2 side is **frozen** in
 * `testdata/v2.3/prefs-2.2.371.json` and `send-queue-2.2.371.json`, never read from the working tree; the 2.3 side is
 * read from the sources (JVM tests can't open SharedPreferences) and through the real codecs. Ph45, Ph49a and Ph49b add
 * their moves (choices by id, one queue file per PC) here.
 */
class PrefsCompat22Test {
    private fun fixture(name: String) = File(RepoFiles.root, "testdata/v2.3/$name").readText()

    private val saved: JsonObject = Json.parseToJsonElement(fixture("prefs-2.2.371.json")).jsonObject
    private val prefs22: JsonArray = saved.getValue("prefs").jsonArray
    private val files22: JsonArray = saved.getValue("files").jsonArray

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
    private fun value(key: String): String = prefs22.map { it.jsonObject }.first { it.text("key") == key }.text("value")
    private fun src(rel: String) = File(RepoFiles.root, "android/app/src/main/java/app/ferry/$rel").readText()

    @Test fun every22KeyIsStillReadTheSameWay() {
        val prefs = src("data/Prefs.kt")
        assertTrue(prefs.contains("getSharedPreferences(\"ferry\""))
        assertEquals(25, prefs22.size)
        for (k in prefs22.map { it.jsonObject }) {
            val const = k.text("const")
            assertTrue("$const renamed or removed", prefs.contains("const val $const = \"${k.text("key")}\""))
            val read = if (k.text("read") == "host") "host($const)" else "sp.${k.text("read")}($const, ${k.text("default")})"
            assertTrue("$const must still be read as $read", prefs.contains(read))
        }
    }

    @Test fun theOtherFilesKeepTheirNames() {
        assertEquals(4, files22.size)
        for (f in files22.map { it.jsonObject }) {
            assertTrue(f.text("file"), src(f.text("class")).contains("getSharedPreferences(\"${f.text("file")}\""))
        }
    }

    @Test fun placesInVideosAndBooksStillDecode() {
        val by = files22.map { it.jsonObject }.associateBy { it.text("file") }
        assertEquals(ResumeRule.Entry(754_000, 3_600_000, 1_782_370_800_000), ResumeRule.decode(by.getValue("resume").text("value")))
        assertEquals("film.mp4|734003200|1764950400000", ResumeRule.key("film.mp4", 734_003_200, 1_764_950_400_000))
        assertEquals(
            ResumeRule.Item("film.mp4", "/api/v1/fs/file?root=videos&p=film.mp4"),
            ResumeRule.decodeItem(by.getValue("resume_items").text("value")),
        )
        assertEquals("book.epub", ResumeRule.decodeItem(by.getValue("book_items").text("value"))?.name)
    }

    @Test fun choicesOf22StillDecode() {
        val pc = value("chosen_pc_name")
        assertEquals(FsLoc("pictures", listOf("Urlaub 2026", "Tag 1")), SendDest.remembered(value("send_dest"), pc))
        assertEquals(SendDest.INBOX, SendDest.remembered(value("send_dest"), "OFFICE"))
        val last = app.ferry.core.FerryJson.decodeFromString(FsLoc.serializer(), value("fs_last_folder"))
        assertEquals(FsLoc("C", listOf("Users", "mia", "Pictures")), last)
        assertEquals(8765, app.ferry.core.HostPort.parse(value("last_pc"))?.port)
    }

    /** Ph49b (design §1.4): the folder 2.2 kept by the PC's name is the one of its id from the first answer on. */
    @Test fun theChoicesOf22MoveToTheId() {
        val pc = DeviceKey("0123456789abcdef", value("chosen_pc_name"))
        val photos = FsLoc("pictures", listOf("Urlaub 2026", "Tag 1"))
        val moved = SendDest.moved(value("send_dest"), pc)!!
        assertEquals(mapOf("OFFICE" to SendDest.INBOX, pc.id!! to photos), SendDest.decode(moved))
        assertEquals("the PC gets another name", photos, SendDest.remembered(moved, pc.copy(name = "Study")))
        // new keys beside 2.2's, which keep their meaning; 2.2 wrote none of them
        val prefs = src("data/Prefs.kt")
        for (k in listOf("chosen_pc_id", "last_tv_id", "fs_last_device")) {
            assertTrue(k, prefs.contains("= \"$k\"") && prefs22.none { it.jsonObject.text("key") == k })
        }
        assertTrue("moved when the PC answers", src("AppGraph.kt").substringAfter("onConnected = {").substringBefore("open = open").contains("SendDest.moved(prefs.sendDest, pc)"))
    }

    /** Ph45: the id is new, made once, and survives `clear()` like the install id; 2.2 wrote none, so nothing can clash. */
    @Test fun theDeviceIdIsNewAndKept() {
        val prefs = src("data/Prefs.kt")
        assertTrue(prefs.contains("const val K_DEVICE_ID = \"device_id\""))
        assertTrue(prefs22.none { it.jsonObject.text("key") == "device_id" })
        val clear = prefs.substringAfter("fun clear()").substringBefore("private fun host")
        assertTrue(clear.contains("putString(K_DEVICE_ID, device)") && clear.contains("putString(K_INSTALL_ID, id)"))
    }

    @Test fun aWaitingSendOf22StillDecodesAndIsWrittenTheSame() {
        val text = fixture("send-queue-2.2.371.json")
        val q = (SendQueueCodec.decode(text) as QueueRead.Ok).queue
        assertEquals(value("chosen_pc_name"), q.pc.name)
        assertEquals(null, q.pc.id) // 2.2 never knew an id
        assertEquals(listOf("IMG_0001.jpg", "Rezept für Käsekuchen.pdf", "video.mp4"), q.items.map { it.name })
        assertEquals(FsLoc("pictures", listOf("Urlaub 2026", "Tag 1")), q.items[0].dest)
        assertTrue(q.items[1].isCopy && q.items[2].state == QueueItem.SHARE_AGAIN && q.sendable.size == 2)
        assertEquals("schema 1, field for field as 2.2.371 wrote it", text, SendQueueCodec.encode(q))
    }

    // ---- Ph49a: the one queue file of 2.2 becomes the file of its PC

    @get:Rule val tmp = TemporaryFolder()
    private var waits: String? = null
    private fun queues() = SendQueues(tmp.root, QueueWaits({ waits }, { waits = it }), {}, ::println)
    private fun old() = File(tmp.root, "send-queue.json")
    private fun put22(text: String = fixture("send-queue-2.2.371.json")): SendQueue {
        old().writeText(text)
        val q = (SendQueueCodec.decode(text) as QueueRead.Ok).queue
        for (c in q.items.mapNotNull { it.copyPath }) File(tmp.root, c).run { parentFile!!.mkdirs(); writeText("x") }
        return q
    }

    @Test fun theWaitingSendOf22IsTakenOverByThePcsName() {
        val q = put22()
        val s = queues()
        s.takeOver("your PC", 1234)
        assertFalse("2.2's file is gone", old().exists())
        val (key, now) = s.read().entries.single()
        assertEquals(QueueFiles.fileKey(DeviceKey(null, q.pc.name)), key)
        assertTrue(key, key.matches(Regex("n-[0-9a-f]{16}")))
        assertEquals("every file, its folder, its state", q.items, now.items)
        assertEquals(q.batch to q.createdMs, now.batch to now.createdMs)
        assertEquals("by the name only: never by an id or the last address", DeviceKey(null, q.pc.name), QueueFiles.device(now))
        assertEquals("its three days go on", 1234L, s.waits.since(key))
        assertEquals("the copy it names stays", 0, s.sweepOrphans())
        assertEquals(1, File(tmp.root, "pending").list()!!.size)
        s.takeOver("your PC", 0) // the next start changes nothing
        assertEquals(mapOf(key to now), queues().read())
    }

    @Test fun aProcessThatEndsBetweenTheTwoStepsTakesItOnce() {
        val q = put22()
        queues().takeOver("your PC", 0)
        put22() // the new file was written, the old one not deleted yet
        val s = queues()
        s.takeOver("your PC", 0)
        assertFalse(old().exists())
        assertEquals("each file once", q.items, s.read().values.single().items)
        // … and before the new file was in place there was only 2.2's: then everything is still to do
        s.deleteAll("test")
        put22()
        File(tmp.root, "send-queue-n-0000.json.tmp").writeText("{half")
        queues().run { takeOver("your PC", 0); assertEquals(q.items, read().values.single().items) }
    }

    @Test fun aFileThatCantBeWrittenLeaves22sWhereItIs() {
        val q = put22()
        val key = QueueFiles.fileKey(DeviceKey(null, q.pc.name))
        File(tmp.root, QueueFiles.fileName(key) + ".tmp").mkdirs() // no file can be made there
        val s = queues()
        s.takeOver("your PC", 0)
        assertTrue(old().exists())
        assertEquals("its copy is still named by it", 0, s.sweepOrphans())
        assertEquals(1, File(tmp.root, "pending").list()!!.size)
        File(tmp.root, QueueFiles.fileName(key) + ".tmp").deleteRecursively()
        queues().run { takeOver("your PC", 0); assertEquals(q.items, read().values.single().items) }
    }

    @Test fun aQueueOf22ForNobodyWaitsForTheFirstPc() {
        put22(fixture("send-queue-2.2.371.json").replace(value("chosen_pc_name"), "your PC"))
        val s = queues()
        s.takeOver("your PC", 0)
        assertTrue(QueueFiles.device(s.read().values.single()).unknown)
    }

    @Test fun aBrokenFileOf22IsPutAsideAndNothingIsDeleted() {
        put22()
        old().writeText("{ not a queue")
        val s = queues()
        assertEquals("the order of the app's start", 0, s.sweepOrphans())
        s.takeOver("your PC", 0)
        assertEquals("nobody knows which copies it needed", 1, File(tmp.root, "pending").list()!!.size)
        assertTrue(s.read().isEmpty())
        assertTrue(File(tmp.root, "send-queue.bad.json").exists())
    }

    @Test fun twoFilesOfOneBatchAreOne() { // the process ended while a queue moved from the name to the id
        val q = put22()
        val s = queues()
        s.takeOver("your PC", 0)
        val id = "0123456789abcdef"
        assertTrue(s.store(id).write(q.copy(pc = q.pc.copy(id = id))))
        assertEquals(2, s.read().size)
        s.takeOver("your PC", 0)
        assertEquals(listOf(id), s.read().keys.toList())
        assertEquals(q.items, s.read().values.single().items)
    }

    @Test fun theThreeDaysCountPerQueue() {
        val w = queues().waits
        w.arm("a", 100)
        w.arm("b", 200)
        w.arm("a", 300) // counts already
        w.stop("b")
        assertEquals(listOf(100L, 200L), listOf(w.since("a"), w.since("b")))
        assertTrue(w.stopped("b") && !w.stopped("a"))
        w.arm("b", 400) // Ferry was opened
        assertEquals(400L, w.since("b"))
        assertFalse(w.stopped("b"))
        w.move("a", "c")
        w.forget("b")
        assertEquals(listOf(0L, 0L, 100L), listOf(w.since("a"), w.since("b"), w.since("c")))
        assertEquals("c=100", waits)
    }
}
