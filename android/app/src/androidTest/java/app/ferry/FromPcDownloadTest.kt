package app.ferry

import android.app.Instrumentation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.download.DownloadStatus
import app.ferry.media.DownloadSinks
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.ferry.ui.common.InstallFlow
import app.ferry.ui.phone.FromPcActions
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/**
 * Phone suite class 7 (plan §4.14) [P7] [A16]: From PC lists PC-B's outbox; tapping `report.pdf` downloads it into a
 * MediaStore row in `Download/Ferry` with the same bytes as a direct GET; downloading it again gives
 * `report (1).pdf` and leaves the first file unchanged (never overwrite). Also: the start-up cleanup deletes Ferry's
 * own pending rows [B7] (API 30+ `QUERY_ARG_MATCH_PENDING` [PR4]), and **Open** hands the file to the system with a
 * read grant. No Compose test rule (the download runs in the service, B50): UiAutomator + app state.
 * The host clears `/sdcard/Download/Ferry` before this class.
 */
@RunWith(AndroidJUnit4::class)
@RequiresApi(30)
class FromPcDownloadTest {
    private val ctx get() = Probe.context
    private val cr get() = ctx.contentResolver
    private val d get() = SendHelpers.device

    /** Records activity starts and blocks them (no PDF viewer is needed): API 26+ `onStartActivity`. */
    private class Recorder : Instrumentation.ActivityMonitor() {
        val intents: MutableList<Intent> = Collections.synchronizedList(mutableListOf())
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_VIEW) return null
            intents += Intent(intent)
            return Instrumentation.ActivityResult(0, null)
        }
    }

    private fun bytes(uri: String): ByteArray = cr.openInputStream(Uri.parse(uri))!!.use { it.readBytes() }

    private fun rows(): List<String> {
        val out = mutableListOf<String>()
        cr.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING),
            Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?")
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("${DownloadSinks.RELATIVE_PATH}/%"))
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            },
            null,
        )?.use { c -> while (c.moveToNext()) out += c.getString(0) + if (c.getInt(1) == 1) " (pending)" else "" }
        return out.sorted()
    }

    private fun status(id: Int): DownloadStatus? = AppGraph.downloads.state.value[id]

    @Test
    fun downloadTwiceNeverOverwrites() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(SendHelpers.pcB)

        // Start-up cleanup [B7] [PR4]: a pending row of Ferry's own (a download cut off by a process death) is deleted.
        val leftover = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "leftover-test.bin")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, DownloadSinks.RELATIVE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })!!
        Probe.record("leftover_before", rows())
        val deleted = DownloadSinks.cleanupLeftovers(ctx)
        Probe.record("leftover_cleanup", "deleted=$deleted rows_after=${rows()}")
        assertTrue("cleanup deleted $deleted rows", deleted >= 1)
        assertTrue("leftover still there: ${rows()}", rows().none { it.startsWith("leftover-test") })
        Probe.record("leftover_uri", "$leftover id=${ContentUris.parseId(leftover)}")

        val rec = Recorder()
        Probe.instrumentation.addMonitor(rec)
        try {
            LaunchHelpers.launch(open = MainActivity.OPEN_FROM_PC).use { sc ->
                // Ph23 (N1): the notification's `open=fromPc` selects the PC tab. Ph27a (adapted, design §4.1/§4.2):
                // its root is the explorer; the outbox is the "Ferry outbox" quick link and a file is saved with the
                // action sheet's "Save to phone" (verified, S2), into Download/Ferry for a document.
                SendHelpers.waitUntil("PC tab", 10_000) { PhoneNav.tab(sc) == app.ferry.ui.nav.Tab.Pc && PhoneNav.screen(sc) == app.ferry.ui.nav.Screen.PcRoot }
                SendHelpers.waitConnected()
                val pc = AppGraph.connection.state.value as ConnectionState.Connected
                assertEquals(SendHelpers.pcB, pc.api.base.toString())
                val outbox = app.ferry.core.fs.FsLoc("outbox")
                SendHelpers.tapUntil("Ferry outbox", By.text("Ferry outbox"),
                    androidx.test.uiautomator.UiSelector().text("Ferry outbox")) { PhoneNav.screen(sc) == app.ferry.ui.nav.Screen.PcFolder(outbox) }
                SendHelpers.waitText("report.pdf", 30_000)
                val loc = outbox.child("report.pdf")
                val id = app.ferry.service.Downloads.fsId(pc.key, loc)
                val direct = Probe.http.newCall(Request.Builder().url(pc.api.absoluteUrl(pc.api.fsFileUrl(loc))).build()).execute().use {
                    check(it.code == 200) { "direct GET → ${it.code}" }
                    it.body!!.bytes()
                }
                SendHelpers.settle()
                Shots.take("from-pc-list")
                val save = ctx.getString(R.string.pc_save)

                // 1st download
                PhoneNav.openSheet("report.pdf") // 2.3 Ph57: a tap shows it
                SendHelpers.tap(save)
                SendHelpers.waitUntil("first download done", 60_000) { status(id) is DownloadStatus.Done }
                val d1 = status(id) as DownloadStatus.Done
                Probe.record("download_1", "${d1.savedAs} ${d1.openUri}")
                assertEquals("report.pdf", d1.savedAs)
                assertArrayEquals("first download bytes", direct, bytes(d1.openUri))
                SendHelpers.waitText(ctx.getString(R.string.pc_saved_as, "report.pdf"), 10_000)
                SendHelpers.settle()
                Shots.take("from-pc-downloaded")

                // 2nd download of the same file: a new entry, the first is untouched
                PhoneNav.openSheet("report.pdf") // 2.3 Ph57: a tap shows it
                SendHelpers.tap(save)
                SendHelpers.waitUntil("second download done", 60_000) {
                    val s = status(id)
                    s is DownloadStatus.Done && s.openUri != d1.openUri
                }
                val d2 = status(id) as DownloadStatus.Done
                Probe.record("download_2", "${d2.savedAs} ${d2.openUri}")
                assertEquals("report (1).pdf", d2.savedAs)
                assertArrayEquals("second download bytes", direct, bytes(d2.openUri))
                assertArrayEquals("first file unchanged", direct, bytes(d1.openUri))
                val names = rows()
                Probe.record("download_rows", names)
                assertEquals(listOf("report (1).pdf", "report.pdf"), names)
                SendHelpers.waitUntil("fs.save logged", 5_000) { SendHelpers.logged("fs.save kind=pdf size=${direct.size} result=ok verified=yes") }
                Thread.sleep(1_000)
                SendHelpers.settle()
                Shots.take("from-pc-downloaded-twice")
                val f = AppGraph.downloads.file(id)!!
                d.pressBack() // the folder → the PC tab's root with its "Saved to phone" rows
                PhoneNav.waitScreen(sc, app.ferry.ui.nav.Screen.PcRoot)

                // Open → the system viewer gets the content URI with a read grant [A16]
                // B86: UiAutomator's copy of Compose's tree can miss the new "Open" button although it is on screen
                // (Ph10 run 2, both attempts; same lag as B57/B82). Tap it when UiAutomator sees it; otherwise run the
                // button's own action (FromPcActions.open), so the intent and its read grant are still checked.
                // B254: the row recomposes while it is found (StaleObjectException, Ph19 and Ph22b both attempts):
                // find + click again, up to 3 times (B149's pattern), then the button's own action as above.
                var clicked = false
                for (attempt in 1..3) {
                    val open = SendHelpers.device.wait(Until.findObject(By.text(ctx.getString(R.string.open))), 10_000) ?: break
                    try {
                        open.click()
                        clicked = true
                        break
                    } catch (e: androidx.test.uiautomator.StaleObjectException) {
                        Probe.record("open_stale", "attempt $attempt")
                    }
                }
                Probe.record("uiautomator_sees_open", clicked)
                if (!clicked) {
                    sc.onActivity { a -> FromPcActions.open(a, f, d2.openUri, InstallFlow(a)) }
                }
                SendHelpers.waitUntil("ACTION_VIEW", 10_000) { rec.intents.isNotEmpty() }
                val v = rec.intents.first()
                Probe.record("open_intent", "${v.data} ${v.type} flags=0x${Integer.toHexString(v.flags)}")
                assertEquals(d2.openUri, v.data.toString())
                assertEquals("application/pdf", v.type)
                assertTrue(v.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            }
        } finally {
            Probe.instrumentation.removeMonitor(rec)
        }
    }
}
