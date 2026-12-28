package app.ferry

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import app.ferry.ui.phone.send.DestProbe
import app.ferry.ui.phone.send.PreviewProbe
import app.ferry.ui.phone.send.SendToProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 Ph51 (D1, H247, design §6): shortcuts on the PC (PC-F, `Documents/Links`): one to a folder opens it and Back is the
 * folder of the shortcut again; one to a photo or a document shows the file; a program, a missing drive and a web page are a
 * sentence with OK; none has a tick box.
 */
@RunWith(AndroidJUnit4::class)
class ShortcutTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val links = FsLoc("T", listOf("Documents", "Links"))

    private fun tapRow(name: String, done: () -> Boolean) = SendHelpers.tapUntil(name, By.text(name), UiSelector().text(name), done)

    private fun here(sc: ActivityScenario<MainActivity>) = PhoneNav.waitScreen(sc, Screen.PcFolder(links), "the folder of the shortcut")

    private fun refused(sc: ActivityScenario<MainActivity>, name: String, reason: String, words: String) {
        tapRow(name) { PcProbe.refused != null }
        assertEquals(name, reason, PcProbe.refused)
        SendHelpers.waitText(words)
        if (reason == "program") {
            SendHelpers.settle()
            Shots.take("pc-shortcut-refused")
        }
        val ok = ctx.getString(R.string.front_ok_button)
        SendHelpers.tapUntil("OK", By.text(ok), UiSelector().text(ok)) { PcProbe.refused == null }
        here(sc)
        assertTrue(SendHelpers.logged("shortcut result=$reason"))
    }

    @Test fun shortcutsAreFollowedOrSayWhyNot() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { PcExplorer.openDeep(it.nav!!, links) }
            SendHelpers.waitUntil("Links listed", 15_000) { PcProbe.loc == links && PcProbe.listing?.entries?.size == 6 }
            SendHelpers.waitText("Summer picture")
            assertFalse("no ending is shown", SendHelpers.hasFresh(By.textContains(".lnk")))
            SendHelpers.settle()
            Shots.take("pc-shortcuts")

            // ---- to a folder: Back is this folder, not the one above the target
            val summer = FsLoc("T", listOf("Photos", "2024"))
            tapRow("Summer") { PhoneNav.screen(sc) == Screen.PcFolder(summer) }
            SendHelpers.waitUntil("its photos", 15_000) { PcProbe.loc == summer && PcProbe.listing?.entries?.size == 5 }
            d.pressBack()
            here(sc)
            assertTrue(SendHelpers.logged("shortcut result=ok"))

            // ---- to a photo and to a document
            tapRow("Summer picture") { PreviewProbe.open }
            SendHelpers.waitText(ctx.getString(R.string.pc_save))
            d.pressBack()
            SendHelpers.waitUntil("closed", 10_000) { !PreviewProbe.open }
            here(sc)
            tapRow("Paper") { app.ferry.ui.reader.phone.PhoneReaderProbe.name == "report.pdf" } // 2.3 Ph57: the reader
            SendHelpers.waitUntil("shown", 30_000) { app.ferry.ui.reader.phone.PhoneReaderProbe.ready }
            d.pressBack()
            SendHelpers.waitUntil("reader closed", 10_000) { app.ferry.ui.reader.phone.PhoneReaderProbe.name == null }
            here(sc)

            // ---- refused, with the reason
            refused(sc, "Start me", "program", ctx.getString(R.string.shortcut_program))
            refused(sc, "Stick", "no_drive", ctx.getString(R.string.shortcut_no_drive, "E"))
            refused(sc, "Web page", "web", ctx.getString(R.string.shortcut_web))

            // ---- H247: a long press ticks nothing
            SendHelpers.clearNodeCache()
            val b = d.findObject(By.text("Paper")).visibleBounds
            d.swipe(b.centerX(), b.centerY(), b.centerX(), b.centerY(), 200)
            SendHelpers.settle()
            assertEquals(emptySet<String>(), PcProbe.selected)
        }
    }

    /** The folder chooser of the Send tab: a shortcut to a folder works there, too, and Back is its own folder. */
    @Test fun theFolderChooserFollowsThem() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            val chip = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(ctx.getString(R.string.dest_chip, "")) + ".* ▾")
            SendHelpers.tapUntil("To: … ▾", By.text(chip), UiSelector().textMatches(chip.pattern())) { SendToProbe.open }
            tapRow(ctx.getString(R.string.send_to_folder)) { DestProbe.chooserOpen }
            tapRow("Test disk (T:)") { DestProbe.chooserAt == FsLoc("T") }
            tapRow("Documents") { DestProbe.chooserAt == FsLoc("T", listOf("Documents")) }
            tapRow("Links") { DestProbe.chooserAt == links }
            tapRow("Summer") { DestProbe.chooserAt == FsLoc("T", listOf("Photos", "2024")) }
            d.pressBack()
            SendHelpers.waitUntil("Back is the folder of the shortcut", 10_000) { DestProbe.chooserAt == links }
            tapRow("Start me") { SendHelpers.hasFresh(By.text(ctx.getString(R.string.shortcut_program))) }
            assertEquals(links, DestProbe.chooserAt)
        }
    }
}
