package app.ferry

import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.SendDest
import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueueRead
import app.ferry.core.queue.SendQueueCodec
import app.ferry.player.ResumeRule
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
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
}
