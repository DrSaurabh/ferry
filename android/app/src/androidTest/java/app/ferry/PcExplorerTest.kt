package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import app.ferry.ui.phone.send.PreviewProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2 Ph27a (X1, X5, M236b/g, M238; design §4.1): the PC tab's explorer against PC-F, whose test drive "T" is the
 * generated tree of `make_fixtures.py fs-tree` (CP238): roots (quick links + the drive), a folder (folders first, no
 * hidden names), the grid for a photo folder (600 photos: one page of 500, "Show more"), the two sort chips
 * (remembered), the breadcrumb, Back up one folder (system and top), search below a folder, the preview overlay from
 * the PC URL, the action sheet for a document, "Last folder" on the root; no zip anywhere (M238).
 */
@RunWith(AndroidJUnit4::class)
class PcExplorerTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val pcF get() = Probe.arg("pcF", "10.0.2.2:18771")

    private fun names(): List<String> = PcProbe.listing?.entries?.map { it.name }.orEmpty()

    private fun open(sc: androidx.test.core.app.ActivityScenario<MainActivity>, text: String, want: FsLoc) {
        SendHelpers.tapUntil(text, By.text(text), UiSelector().text(text)) { PhoneNav.screen(sc) == Screen.PcFolder(want) }
        SendHelpers.waitUntil("listing of $want", 15_000) { PcProbe.loc == want }
    }

    @Test
    fun browseSortSearchPreview() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(pcF)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            PhoneNav.tapTab(sc, Tab.Pc)
            PhoneNav.waitScreen(sc, Screen.PcRoot)
            SendHelpers.waitText(ctx.getString(R.string.pc_quick_links), 15_000)
            SendHelpers.waitText("Test disk (T:)")
            assertTrue("Ferry inbox link", d.hasObject(By.text("Ferry inbox")))
            assertFalse("no last folder yet", d.hasObject(By.textContains(ctx.getString(R.string.pc_last_folder, "").trim())))
            SendHelpers.settle()
            Shots.take("pc-root")

            // ---- The drive: folders first, no dot names (§8.2), the list (few media).
            val t = FsLoc("T")
            open(sc, "Test disk (T:)", t)
            val top = names()
            Probe.record("pc_t", top)
            assertEquals(listOf("Apps", "Books", "Documents", "Empty folder", "Photos", "Send here", "Videos"), top.take(7))
            assertTrue(top.toString(), "Shortcut to notes.lnk" in top)
            assertTrue(top.toString(), top.none { it.startsWith(".") })
            assertFalse("list for a folder of folders", PcProbe.grid)
            SendHelpers.settle()
            Shots.take("pc-folder-list")

            // ---- A photo folder: the grid; 600 entries in pages of 500.
            open(sc, "Photos", t.child("Photos"))
            open(sc, "Holiday 600", t.child("Photos").child("Holiday 600"))
            assertTrue("grid for photos", PcProbe.grid)
            assertEquals(600, PcProbe.listing!!.total)
            assertEquals(500, PcProbe.listing!!.entries.size)
            assertEquals("IMG_0001.jpg", names().first())
            SendHelpers.settle()
            Shots.take("pc-folder-grid")

            // ---- Sort chips (remembered, M236g): Date ↓, then Name ↑ again.
            val lists = AppGraph.ringLog.snapshot().count { it.contains(" fs.list ") }
            // tapUntil (fresh node, tap by bounds): the grid's thumbnails arriving made the chip's node go stale
            // three times in a row for tap() (run 49387429363).
            val dateChip = ctx.getString(R.string.pc_sort_date)
            SendHelpers.tapUntil("Date chip", By.text(dateChip), UiSelector().text(dateChip)) { AppGraph.prefs.fsSort == "date" }
            SendHelpers.waitUntil("date sort", 10_000) { AppGraph.prefs.fsSort == "date" && AppGraph.ringLog.snapshot().count { it.contains(" fs.list ") } > lists }
            SendHelpers.waitUntil("date listing", 10_000) { PcProbe.listing?.entries?.size == 500 }
            Probe.record("pc_date_first", names().take(3))
            val nameChip = ctx.getString(R.string.pc_sort_name)
            SendHelpers.tapUntil("Name chip", By.text(nameChip), UiSelector().text(nameChip)) { AppGraph.prefs.fsSort == "name" }
            SendHelpers.waitUntil("name sort", 10_000) { AppGraph.prefs.fsSort == "name" && names().firstOrNull() == "IMG_0001.jpg" }

            // ---- Back = up one folder: system Back, then the top Back.
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.PcFolder(t.child("Photos")), "system Back → Photos")
            PhoneNav.tapTopBack { PhoneNav.screen(sc) == Screen.PcFolder(t) }

            // ---- Breadcrumb: Photos › 2024, then the "T:" crumb jumps back up.
            open(sc, "Photos", t.child("Photos"))
            open(sc, "2024", t.child("Photos").child("2024"))
            assertEquals(listOf("Beach 1.jpg", "Beach 2.jpg", "Beach 3.jpg", "Beach 4.jpg", "Beach 5.jpg"), names())
            SendHelpers.tapUntil("crumb T:", By.text("T: ›"), UiSelector().text("T: ›")) { PhoneNav.screen(sc) == Screen.PcFolder(t) }

            // ---- Preview overlay from the PC URL (M236b): a photo of Photos/2024; Back closes it.
            open(sc, "Photos", t.child("Photos"))
            open(sc, "2024", t.child("Photos").child("2024"))
            SendHelpers.clickDesc("Beach 2.jpg")
            SendHelpers.waitUntil("preview open", 10_000) { PreviewProbe.open }
            assertEquals(1, PreviewProbe.page)
            SendHelpers.waitText(ctx.getString(R.string.pc_save))
            SendHelpers.settle()
            Shots.take("pc-preview")
            d.pressBack()
            SendHelpers.waitUntil("preview closed", 10_000) { !PreviewProbe.open }
            assertEquals(Screen.PcFolder(t.child("Photos").child("2024")), PhoneNav.screen(sc))

            // ---- Search below T (X5): the five Beach photos with their folder; a document hit opens the sheet.
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.PcFolder(t.child("Photos")))
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.PcFolder(t))
            SendHelpers.tapUntil("search", By.desc(ctx.getString(R.string.pc_search)), UiSelector().description(ctx.getString(R.string.pc_search))) {
                SendHelpers.hasFresh(By.clazz("android.widget.EditText"))
            }
            PcProbe.searchHits = null
            val go = ctx.getString(R.string.pc_search)
            d.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)!!.text = "beach"
            SendHelpers.tapUntil("search go", By.desc(go), UiSelector().description(go)) { PcProbe.searchHits != null }
            SendHelpers.waitUntil("search hits", 15_000) { PcProbe.searchHits?.size == 5 }
            assertEquals(List(5) { listOf("Photos", "2024", "Beach ${it + 1}.jpg") }, PcProbe.searchHits)
            SendHelpers.waitText("Beach 3.jpg")
            SendHelpers.settle()
            Shots.take("pc-search")
            d.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)!!.text = "report"
            SendHelpers.tapUntil("search go 2", By.desc(go), UiSelector().description(go)) { PcProbe.searchHits?.size == 1 }
            SendHelpers.waitUntil("report hit", 15_000) { PcProbe.searchHits == listOf(listOf("Documents", "report.pdf")) }
            PhoneNav.openSheet("report.pdf") // 2.3 Ph57: a tap shows the file, the sheet is behind ⋮
            SendHelpers.settle()
            Shots.take("pc-sheet")
            assertFalse("no zip action (M238)", d.hasObject(By.textContains("zip")))
            d.pressBack() // the sheet closes (the safe answer)
            SendHelpers.waitUntil("sheet closed", 10_000) { PcProbe.sheetFor == null }
            SendHelpers.tapUntil("report.pdf", By.text("report.pdf"), UiSelector().text("report.pdf")) { app.ferry.ui.reader.phone.PhoneReaderProbe.name == "report.pdf" }
            SendHelpers.waitUntil("the PDF", 30_000) { app.ferry.ui.reader.phone.PhoneReaderProbe.ready }
            d.pressBack() // back to the search as it was
            SendHelpers.waitText("report.pdf")
            d.pressBack() // the search closes
            SendHelpers.waitUntil("search closed", 10_000) { !SendHelpers.hasFresh(By.clazz("android.widget.EditText")) }
            assertEquals(Screen.PcFolder(t), PhoneNav.screen(sc))

            // ---- Root: "Last folder" (X1), then Back at the root → Send.
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.PcRoot)
            assertEquals(t, PcExplorer.lastFolder((AppGraph.connection.state.value as app.ferry.net.ConnectionState.Connected).key))
            SendHelpers.waitText(ctx.getString(R.string.pc_last_folder, "T:"))
            d.pressBack()
            PhoneNav.waitSend(sc, "Back at the PC root → Send")

            for (e in listOf("fs.list root=T depth=0", "fs.search root=T depth=0 results=5", "fs.open root=T depth=2 kind=pdf result=ok")) {
                assertTrue("logged: $e", SendHelpers.logged(e))
            }
        }
    }
}
