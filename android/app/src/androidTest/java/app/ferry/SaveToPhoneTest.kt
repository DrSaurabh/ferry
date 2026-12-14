package app.ferry

import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.core.HostPort
import app.ferry.core.download.DownloadStatus
import app.ferry.core.fs.FsLoc
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.service.Downloads
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import app.ferry.ui.phone.send.PreviewProbe
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2 Ph27a (X2, S2, M238; design §4.2): Save to phone from PC-F's test drive. Two photos picked by long-press + tap
 * → "Save 2 to phone" → `Pictures/Ferry`; a video from the preview overlay → `Movies/Ferry`; a text file from the
 * action sheet → `Download/Ferry`. Each is byte-identical to the PC's file and was checked with `fs/hash`
 * (`fs.save … verified=yes`, `verify dir=down result=ok`). [PO214] PC-I2 (`--test-flip-hash=2`, whose next two
 * fs/hash answers are wrong): "Couldn't copy intact", nothing kept.
 */
@RunWith(AndroidJUnit4::class)
class SaveToPhoneTest {
    private val ctx get() = Probe.context
    private val cr get() = ctx.contentResolver
    private val d get() = SendHelpers.device
    private val pcF get() = Probe.arg("pcF", "10.0.2.2:18771")

    private val places = listOf(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/Ferry",
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/Ferry",
        MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/Ferry",
    )

    private fun query(uri: Uri, path: String): List<Pair<Long, String>> {
        val out = mutableListOf<Pair<Long, String>>()
        cr.query(uri, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?")
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$path/%"))
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }, null)?.use { c -> while (c.moveToNext()) out += c.getLong(0) to c.getString(1) }
        return out
    }

    /** Rows this run added (rows of an earlier install can't be deleted by this one: RecoverableSecurityException). */
    private var before: List<Set<String>> = emptyList()

    private fun clearOwn() {
        for ((uri, path) in places) for ((id, _) in query(uri, path)) {
            runCatching { cr.delete(android.content.ContentUris.withAppendedId(uri, id), null, null) }
        }
        before = places.indices.map { i -> query(places[i].first, places[i].second).map { it.second }.toSet() }
    }

    private fun names(i: Int) = query(places[i].first, places[i].second).map { it.second }.filter { it !in before[i] }.sorted()

    private fun bytes(uri: String): ByteArray = cr.openInputStream(Uri.parse(uri))!!.use { it.readBytes() }

    private fun direct(loc: FsLoc): ByteArray {
        val api = (AppGraph.connection.state.value as ConnectionState.Connected).api
        return Probe.http.newCall(Request.Builder().url(api.absoluteUrl(api.fsFileUrl(loc))).build()).execute().use {
            check(it.code == 200) { "direct GET → ${it.code}" }
            it.body!!.bytes()
        }
    }

    private fun done(loc: FsLoc): DownloadStatus.Done {
        val id = Downloads.fsId(loc)
        SendHelpers.waitUntil("saved ${loc.name}", 60_000) {
            val s = AppGraph.downloads.state.value[id]
            check(s !is DownloadStatus.Failed) { "save of ${loc.name} failed: $s" }
            s is DownloadStatus.Done
        }
        return AppGraph.downloads.state.value[id] as DownloadStatus.Done
    }

    @Test
    fun photosVideoAndDocumentAreSavedVerified() {
        // Earlier runs' files of this app in the three folders are removed first (never-overwrite would rename).
        clearOwn()
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(pcF)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            val t = FsLoc("T")
            val y = FsLoc("T", listOf("Photos", "2024"))
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { PcExplorer.openDeep(it.nav!!, y) }
            PhoneNav.waitScreen(sc, Screen.PcFolder(y))
            SendHelpers.waitUntil("2024 listed", 15_000) { PcProbe.loc == y && PcProbe.grid }

            // ---- Two photos: long-press one (selection), tap another, "Save 2 to phone" (M238: instead of a zip).
            SendHelpers.longClickDesc("Beach 1.jpg")
            SendHelpers.waitUntil("selection", 10_000) { PcProbe.selected == setOf("Beach 1.jpg") }
            SendHelpers.clickDesc("Beach 2.jpg")
            SendHelpers.waitUntil("two picked", 10_000) { PcProbe.selected == setOf("Beach 1.jpg", "Beach 2.jpg") }
            SendHelpers.settle()
            Shots.take("pc-select")
            SendHelpers.tap(ctx.getString(R.string.pc_save_n, 2))
            for (n in listOf("Beach 1.jpg", "Beach 2.jpg")) {
                val loc = y.child(n)
                val s = done(loc)
                assertTrue("${s.savedAs} for $n", s.savedAs.startsWith(n.substringBeforeLast('.')))
                assertArrayEquals(n, direct(loc), bytes(s.openUri))
            }
            assertEquals(2, names(0).size)

            // ---- A video from the preview overlay's action → Movies/Ferry.
            sc.onActivity { a -> a.nav!!.popTo(Screen.PcFolder(t)) }
            PhoneNav.waitScreen(sc, Screen.PcFolder(t))
            SendHelpers.tap("Videos")
            PhoneNav.waitScreen(sc, Screen.PcFolder(t.child("Videos")))
            SendHelpers.waitUntil("Videos listed", 15_000) { PcProbe.loc == t.child("Videos") }
            SendHelpers.clickDesc("clip.mp4")
            SendHelpers.waitUntil("preview open", 10_000) { PreviewProbe.open }
            SendHelpers.tap(ctx.getString(R.string.pc_save))
            val v = t.child("Videos").child("clip.mp4")
            val vs = done(v)
            assertArrayEquals("clip.mp4", direct(v), bytes(vs.openUri))
            assertEquals(listOf(vs.savedAs), names(1))
            d.pressBack()
            SendHelpers.waitUntil("preview closed", 10_000) { !PreviewProbe.open }

            // ---- A text file from the action sheet → Download/Ferry.
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.PcFolder(t))
            SendHelpers.tap("Documents")
            SendHelpers.waitUntil("Documents listed", 15_000) { PcProbe.loc == t.child("Documents") }
            SendHelpers.tap("notes.txt")
            SendHelpers.waitUntil("sheet", 10_000) { PcProbe.sheetFor == "notes.txt" }
            SendHelpers.tap(ctx.getString(R.string.pc_save))
            val n = t.child("Documents").child("notes.txt")
            val ns = done(n)
            assertArrayEquals("notes.txt", direct(n), bytes(ns.openUri))
            assertEquals(listOf(ns.savedAs), names(2))
            SendHelpers.waitText(ctx.getString(R.string.pc_saved_as, ns.savedAs), 10_000)
            SendHelpers.settle()
            Shots.take("pc-saved")

            // ---- Every save was verified (S2) and logged (B20).
            SendHelpers.waitUntil("fs.save lines", 5_000) {
                AppGraph.ringLog.snapshot().count { it.contains(" fs.save ") && it.contains("result=ok verified=yes") } >= 4
            }
            assertTrue(AppGraph.ringLog.snapshot().count { it.contains(" verify dir=down result=ok") } >= 4)
            assertTrue("no unverified save", AppGraph.ringLog.snapshot().none { it.contains("not verified") })
            assertTrue(d.hasObject(By.textContains("notes.txt")))
        }
    }

    @Test
    fun twoWrongHashesKeepNothing() {
        clearOwn()
        val pcI2 = Probe.arg("pcI2", "10.0.2.2:18773")
        val name = "flip-" + System.currentTimeMillis() + ".txt"
        val body = "Ferry Ph27a: two wrong hashes, nothing kept\n".repeat(200).toByteArray()
        // A file in PC-I2's Ferry inbox (a plain 2.1-style upload: no trailer, so none of its flips is used here).
        val up = Request.Builder().url("http://$pcI2/api/v1/upload?name=$name&size=${body.size}&mtime=1700000000000")
            .post(okhttp3.RequestBody.create(null, body)).build()
        Probe.http.newCall(up).execute().use { check(it.code == 200) { "upload → ${it.code} ${it.body?.string()}" } }
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(pcI2)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            val inbox = FsLoc("inbox")
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { PcExplorer.openDeep(it.nav!!, inbox) }
            SendHelpers.waitUntil("inbox listed", 15_000) { PcProbe.loc == inbox }
            SendHelpers.tap(name)
            SendHelpers.waitUntil("sheet", 10_000) { PcProbe.sheetFor == name }
            SendHelpers.tap(ctx.getString(R.string.pc_save))
            val id = Downloads.fsId(inbox.child(name))
            SendHelpers.waitUntil("refused as not intact", 90_000) {
                AppGraph.downloads.state.value[id] == DownloadStatus.Failed(app.ferry.core.download.DownloadFail.NOT_INTACT)
            }
            SendHelpers.waitText(ctx.getString(R.string.dl_failed_intact), 10_000)
            SendHelpers.settle()
            Shots.take("pc-save-not-intact")
            assertEquals("nothing kept", emptyList<String>(), names(2))
            val log = AppGraph.ringLog.snapshot()
            // one mismatch line per wrong hash (the first → fetched once more, the second → refused), then failed
            assertEquals(2, log.count { it.contains(" verify dir=down result=mismatch") && it.contains(name) })
            assertTrue(log.any { it.contains(" verify dir=down result=failed") && it.contains(name) })
            SendHelpers.waitUntil("fs.save failed line", 5_000) {
                SendHelpers.logged("fs.save kind=text size=${body.size} result=not_intact verified=no")
            }
        }
    }
}
