package app.ferry

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.SendDest
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.ItemStatus
import app.ferry.media.PreparedItem
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.phone.send.DestProbe
import app.ferry.ui.phone.send.SendToProbe
import app.ferry.ui.phone.send.SendTarget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 2.2 Ph27b (X3, M233, M234, M244(3); design §3.4, §8.3) against PC-F (test drive "T", `make_fixtures.py fs-tree`):
 * the destination chip opens the folder chooser; T: › Send here; Back = up one folder (M233); New folder prefilled with
 * today's date (no picks, M234), Create; Send here → the chip and the per-PC memory; a picked photo lands in that
 * folder (checked with `fs/list`); a `.bat` there is refused with the M244(3) sentence and **Send to Ferry inbox
 * instead** puts it into the inbox. Needs the PICK_ photos (`push_pick_photos`, above) and media access.
 */
@RunWith(AndroidJUnit4::class)
class SendToFolderTest {
    private val ctx get() = Probe.context
    private val pcF get() = Probe.arg("pcF", "10.0.2.2:18771")

    private fun api() = (AppGraph.connection.state.value as ConnectionState.Connected).api

    /**
     * Taps the upper (or lower) of the nodes with [text] ("Send here" is a folder row and the button) until [done]; the
     * bounds are read at once and a stale node is looked up again (run 49668286303: the rows went stale after Back).
     */
    private fun tapNth(text: String, upper: Boolean, done: () -> Boolean) {
        repeat(6) {
            SendHelpers.clearNodeCache()
            val r = SendHelpers.device.findObjects(By.text(text)).mapNotNull { o -> runCatching { o.visibleBounds }.getOrNull() }
            val b = if (upper) r.minByOrNull { it.centerY() } else r.maxByOrNull { it.centerY() }
            if (b != null) SendHelpers.device.click(b.centerX(), b.centerY())
            val end = System.currentTimeMillis() + 4_000
            while (System.currentTimeMillis() < end) {
                if (done()) return
                Thread.sleep(100)
            }
        }
        throw AssertionError("tapping $text had no effect")
    }

    private fun tapText(what: String, done: () -> Boolean) =
        SendHelpers.tapUntil(what, By.text(what), UiSelector().text(what), done)

    @Test
    fun chooseNewFolderSendAndRefusedScript() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(pcF)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            val pcName = (AppGraph.connection.state.value as ConnectionState.Connected).name
            assertEquals(SendDest.INBOX, SendTarget.chosen((AppGraph.connection.state.value as ConnectionState.Connected).key))
            val chip = ctx.getString(R.string.dest_chip, "$pcName › " + ctx.getString(R.string.dest_inbox)) + " ▾"
            SendHelpers.waitText(chip, 15_000)
            SendHelpers.settle()
            Shots.take("send-dest-chip")

            // ---- The chooser: roots, then T: › Send here; Back = up one folder (M233).
            // 2.3 Ph50: the chip opens "Send to"; the folders are behind the line under the PC in use
            SendHelpers.tapUntil("dest chip", By.text(chip), UiSelector().text(chip)) { SendToProbe.open }
            tapText(ctx.getString(R.string.send_to_folder)) { DestProbe.chooserOpen }
            SendHelpers.waitText("Test disk (T:)", 15_000)
            tapText("Test disk (T:)") { DestProbe.chooserAt == FsLoc("T") }
            SendHelpers.waitText("Send here", 15_000)
            val sendHere = FsLoc("T", listOf("Send here"))
            // "Send here" is both a folder row and the button: the row is the upper one.
            SendHelpers.waitUntil("Send here row", 10_000) {
                SendHelpers.clearNodeCache() // B280: both were on the screenshot, one was missing in the node cache for 10 s
                SendHelpers.device.findObjects(By.text("Send here")).size >= 2
            }
            tapNth("Send here", upper = true) { DestProbe.chooserAt == sendHere }
            SendHelpers.device.pressBack()
            SendHelpers.waitUntil("Back = up one folder", 10_000) { DestProbe.chooserAt == FsLoc("T") && DestProbe.chooserOpen }
            tapNth("Send here", upper = true) { DestProbe.chooserAt == sendHere }

            // ---- New folder: prefilled with today's date (no picks), selected; Create is one tap (M234).
            val today = SendDest.newFolderName(null, System.currentTimeMillis())
            val newFolder = ctx.getString(R.string.dest_new_folder)
            SendHelpers.tapUntil("New folder", By.text(newFolder), UiSelector().text(newFolder)) { SendHelpers.hasFresh(By.text(today)) }
            SendHelpers.settle()
            Shots.take("send-new-folder")
            val create = ctx.getString(R.string.dest_create)
            val made = sendHere.child(today)
            tapText(create) { DestProbe.chooserAt == made }
            assertTrue(SendHelpers.logged("fs.mkdir result=ok") || SendHelpers.logged("fs.mkdir result=existed"))
            SendHelpers.settle()
            Shots.take("send-folder-chooser")

            // ---- Send here (the button): chip + memory per PC; the chooser closes.
            val button = ctx.getString(R.string.dest_send_here)
            tapNth(button, upper = false) { !DestProbe.chooserOpen }
            assertEquals(made, SendTarget.chosen((AppGraph.connection.state.value as ConnectionState.Connected).key))
            assertTrue(SendHelpers.logged("dest root=T depth=2 result=chosen"))
            SendHelpers.waitText(ctx.getString(R.string.dest_chip, "$pcName › $today") + " ▾", 10_000)

            // ---- A picked photo lands in that folder.
            val runs = SendHelpers.finishedRuns()
            SendHelpers.pick("PICK_A1.jpg")
            PhoneNav.waitSelection(sc, "PICK_A1.jpg")
            PhoneNav.tapPickerSend()
            SendHelpers.waitUntil("send finished", 60_000) { SendHelpers.finishedRuns() > runs }
            val listed = runBlocking { api().fsList(made).entries.map { it.name } }
            Probe.record("dest_listing", listed)
            assertTrue(listed.toString(), "PICK_A1.jpg" in listed)

            // ---- A script into that folder: refused (M206/M244(3)), then one tap → the Ferry inbox.
            val bat = File(ctx.filesDir, "run.bat").apply { writeText("echo Ferry test\r\n") }
            val id = AppGraph.transfers.newId()
            val runs2 = SendHelpers.finishedRuns()
            AppGraph.transfers.add(listOf(PreparedItem(id, Uri.fromFile(bat), "run.bat", bat.length(), bat.lastModified(),
                requireOriginal = false, original = true, dest = made)), AppGraph.pcTarget(), made)
            SendHelpers.waitTransfer("refused script", 30_000) { s ->
                s?.items?.any { it.id == id && it.status == ItemStatus.Failed(FailReason.ProgramRefused, "Ferry only puts programs and scripts into the Ferry inbox.") } == true
            }
            SendHelpers.waitUntil("run finished", 30_000) { SendHelpers.finishedRuns() > runs2 }
            val instead = ctx.getString(R.string.send_to_inbox_instead)
            SendHelpers.waitText(instead, 15_000)
            SendHelpers.settle()
            Shots.take("send-refused-script")
            tapText(instead) {
                AppGraph.transfers.state.value?.items?.any { it.id == id && it.status !is ItemStatus.Failed } == true
            }
            SendHelpers.waitTransfer("script in the inbox", 30_000) { s ->
                s?.items?.any { it.id == id && it.status is ItemStatus.Saved } == true
            }
            val inbox = runBlocking { api().fsList(SendDest.INBOX).entries.map { it.name } }
            assertTrue(inbox.toString(), inbox.any { it.startsWith("run") && it.endsWith(".bat") })
            assertFalse("never in the chosen folder", runBlocking { api().fsList(made).entries.any { it.name == "run.bat" } })
            bat.delete()
        }
    }

    /** Design §3.4: a remembered folder that is gone → the chip shows the inbox + the one-line note; memory reset. */
    @Test
    fun goneFolderFallsBackToInbox() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(pcF)
        val pcName = LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            (AppGraph.connection.state.value as ConnectionState.Connected).name
        }
        // as 2.2 kept it, by the PC's name: the first answer moves it to the id (2.3, design §1.4)
        AppGraph.prefs.sendDest = SendDest.remember(null, pcName, FsLoc("T", listOf("Gone folder")))
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            SendHelpers.waitText(ctx.getString(R.string.dest_fallback_note), 20_000)
            SendHelpers.waitText(ctx.getString(R.string.dest_chip, "$pcName › " + ctx.getString(R.string.dest_inbox)) + " ▾", 10_000)
            assertEquals(SendDest.INBOX, SendTarget.chosen((AppGraph.connection.state.value as ConnectionState.Connected).key))
            assertTrue(SendHelpers.logged("dest root=T depth=1 result=fallback fallback=inbox reason=gone"))
        }
    }
}
