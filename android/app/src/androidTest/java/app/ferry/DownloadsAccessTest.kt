package app.ferry

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.core.FerryJson
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsRoots
import app.ferry.media.DownloadSinks
import app.ferry.media.DownloadSinks.Place
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.share.DownloadsAccess
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 Ph48 (design §3.4), Android 11 and newer, over HTTP as another device: an updated phone is asked once, over the first visit
 * to the PC tab; refused, others see photos and Ferry's own files in Downloads and are told so; allowed, they see everything.
 * And with that permission Ferry still changes no file of another app (rule 0). It begins refused (host step `all_files`); that
 * it is taken back while Ferry runs is the host's part (`all_files_withdrawn`), because Android ends Ferry then.
 */
@RunWith(AndroidJUnit4::class)
class DownloadsAccessTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val stamp = "da" + System.currentTimeMillis() % 10_000_000
    private val title get() = ctx.getString(R.string.setup_downloads_title)

    @After fun tidy() {
        ShareClient.waitOff()
        Place.values().forEach { p -> PublicFolders.list(p).filter { it.name.contains(stamp) }.forEach { it.delete() } }
        SendHelpers.shell("rm -f /sdcard/Download/Ferry/$stamp.pdf")
    }

    private fun roots() = FerryJson.decodeFromString(FsRoots.serializer(), ShareClient.get("fs/roots").body)
    private fun folder() = FerryJson.decodeFromString(FsListing.serializer(), ShareClient.get("fs/list?root=downloads&p=ferry-ci").body)
    private fun shellSha(path: String) = SendHelpers.shell("sha256sum $path").substringBefore(' ')
    private fun code(call: String, name: String) = ShareClient.get("fs/$call?root=downloads&p=ferry-ci&p=$name").code

    private fun top() = SendHelpers.shell("dumpsys activity activities").lineSequence().firstOrNull { it.contains("topResumedActivity") || it.contains("mResumedActivity") }.orEmpty()

    @Test fun askedOnceRefusedAndAllowed() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.downloadsStepSeen = false // as after the update from 2.2
        assertFalse("the suite starts refused", DownloadsAccess.full(ctx))
        ShareClient.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            assertFalse("not before the tab is visited", d.hasObject(By.text(title)))
            PhoneNav.select(sc, Tab.Pc)
            SendHelpers.waitText(title)
            SendHelpers.settle()
            Shots.take("downloads-step")
            val skip = ctx.getString(R.string.setup_skip)
            SendHelpers.tapUntil("Skip", By.text(skip), UiSelector().text(skip)) { AppGraph.prefs.downloadsStepSeen }
            assertTrue(SendHelpers.logged("perm name=all_files result=skipped"))
            PhoneNav.select(sc, Tab.Send)
            PhoneNav.select(sc, Tab.Pc)
            PhoneNav.waitScreen(sc, Screen.PcRoot)
            SendHelpers.settle()
            assertFalse("once", d.hasObject(By.text(title)))

            // ---- refused: photos and own files only, and they are told
            assertEquals(listOf("photos", "downloads"), roots().roots.map { it.id })
            assertEquals("own_files_only", roots().note)
            assertEquals(listOf("other.jpg") to "own_files_only", folder().let { l -> l.entries.map { it.name } to l.note })
            assertEquals("not by its name either", listOf(404, 404), listOf("file", "hash").map { code(it, "other.pdf") })
            assertEquals(200, code("file", "other.jpg"))

            // ---- Settings: the row, Android's page, allowed there (by the shell, its switch looks different everywhere)
            sc.onActivity { it.nav!!.push(Screen.Settings) }
            PhoneNav.waitScreen(sc, Screen.Settings)
            val row = ctx.getString(R.string.settings_downloads)
            SendHelpers.scrollToText(row)
            SendHelpers.waitText(ctx.getString(R.string.settings_downloads_off))
            SendHelpers.settle()
            Shots.take("settings-downloads-off")
            SendHelpers.tap(row)
            SendHelpers.waitUntil("Android's page", 15_000) { top().contains("com.android.settings") }
            SendHelpers.settle()
            Shots.take("downloads-system-page")
            SendHelpers.shell("appops set ${ctx.packageName} MANAGE_EXTERNAL_STORAGE allow")
            d.pressBack()
            SendHelpers.waitUntil("the real state is read on return", 15_000) { SendHelpers.logged("perm name=all_files result=granted") }
            SendHelpers.waitText(ctx.getString(R.string.settings_downloads_on))
            SendHelpers.settle()
            Shots.take("settings-downloads-on")

            // ---- allowed: everything, byte for byte
            SendHelpers.waitUntil("answering again", 10_000) { ShareClient.port != null }
            assertTrue(DownloadsAccess.full(ctx))
            assertEquals(listOf("other.jpg", "other.pdf"), folder().entries.map { it.name })
            assertEquals(DownloadsAccess.note(ctx), folder().note)
            val pdf = shellSha("/sdcard/Download/ferry-ci/other.pdf")
            assertTrue("$pdf", ShareClient.get("fs/hash?root=downloads&p=ferry-ci&p=other.pdf").body.contains(pdf))
            assertEquals(200, code("file", "other.pdf"))
            Probe.record("downloads_access", "sdk=${Build.VERSION.SDK_INT} allowed: ${folder().entries.map { it.name }} note=${folder().note}")

            // ---- rule 0: with this permission Android would let Ferry replace and delete files of others; it doesn't.
            SendHelpers.shell("mkdir -p /sdcard/Download/Ferry")
            SendHelpers.shell("cp /sdcard/Download/ferry-ci/other.pdf /sdcard/Download/Ferry/$stamp.pdf")
            SendHelpers.shell("content call --uri content://media --method scan_volume --arg external_primary")
            assertEquals(pdf, shellSha("/sdcard/Download/Ferry/$stamp.pdf"))
            val mine = ByteArray(40_000) { (it * 3).toByte() }
            val a = ShareClient.send("$stamp.pdf", mine, "eeee;1;1")
            assertEquals("$a", 200, a.code)
            assertTrue("a name of its own: $a", a.body.contains("\"renamed\""))
            assertEquals("the other app's file is untouched", pdf, shellSha("/sdcard/Download/Ferry/$stamp.pdf"))
            val arrived = PublicFolders.list(Place.Downloads).filter { it.name.startsWith(stamp) && it.name != "$stamp.pdf" }.single()
            assertEquals(Probe.sha256(mine), Probe.sha256(arrived.bytes()))
            // the cleaning at the start takes only Ferry's own unfinished files
            SendHelpers.shell("content insert --uri content://media/external/downloads --bind _display_name:s:$stamp-theirs.bin --bind relative_path:s:Download/Ferry --bind is_pending:i:1")
            fun theirs() = PublicFolders.list(Place.Downloads).count { it.pending && it.name.contains("$stamp-theirs") }
            val seen = theirs()
            DownloadSinks.cleanupLeftovers(ctx)
            Probe.record("downloads_cleanup", "unfinished file of another app: seen $seen, afterwards ${theirs()}")
            assertEquals("an unfinished file of another app stays", seen, theirs())
            SendHelpers.shell("content delete --uri content://media/external/downloads --where _display_name='$stamp-theirs.bin'")
        }
    }
}
