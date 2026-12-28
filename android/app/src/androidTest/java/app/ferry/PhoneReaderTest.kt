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
import app.ferry.ui.reader.PagedReader
import app.ferry.ui.reader.phone.PhoneReaderProbe
import app.ferry.ui.reader.phone.ReaderPanel
import app.ferry.ui.reader.phone.ReaderTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * 2.3 Ph57 (E1, design §8.7): the phone's reader with PC-F's files: real pages, taps on the thirds, swipes, the bar with text
 * size, Chapters and Go to, the order of Back, a link, turning the phone, the kept place, the screen that stays on; a PDF with
 * its zoom.
 */
@RunWith(AndroidJUnit4::class)
class PhoneReaderTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val docs = FsLoc("T", listOf("Documents"))
    private val dir = docs.child("Reader")
    private val r: PagedReader get() = PhoneReaderProbe.reader!!

    @After fun upright() {
        ReaderTime.keepOnMs = ReaderTime.DEFAULT_MS
        d.setOrientationNatural()
        d.unfreezeRotation()
    }

    private fun start(loc: FsLoc, test: (ActivityScenario<MainActivity>) -> Unit) {
        AppGraph.docs.clear()
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { PcExplorer.openDeep(it.nav!!, loc) }
            SendHelpers.waitUntil("$loc listed", 20_000) { PcProbe.loc == loc && PhoneNav.screen(sc) == Screen.PcFolder(loc) }
            test(sc)
        }
    }

    private fun open(name: String) {
        SendHelpers.tapUntil(name, By.text(name), UiSelector().text(name)) { PhoneReaderProbe.name == name }
        ready(name)
    }

    private fun ready(what: String) = SendHelpers.waitUntil("$what is shown", 60_000) {
        check(PhoneReaderProbe.message == null) { "message " + ctx.getString(PhoneReaderProbe.message!!) }
        PhoneReaderProbe.ready
    }

    private fun tapAt(x: Float) = d.click((d.displayWidth * x).toInt(), d.displayHeight * 2 / 5)
    private fun panel(p: ReaderPanel) = SendHelpers.waitUntil("panel $p", 10_000) { PhoneReaderProbe.panel == p }
    private fun press(text: String, done: () -> Boolean) = SendHelpers.tapUntil(text, By.text(text), UiSelector().text(text), done)

    @Test fun aBook() = start(dir) { sc ->
        open("Long book.epub")
        assertTrue("real pages: ${r.pages}", r.pages > 2)
        assertEquals(0, r.page)
        assertEquals("The quiet river", r.source.title)
        SendHelpers.settle()
        Shots.take("reader-book") // with the hint of the first time

        // ---- taps and swipes
        tapAt(0.85f)
        SendHelpers.waitUntil("a tap on the right: next page", 10_000) { r.page == 1 }
        tapAt(0.15f)
        SendHelpers.waitUntil("a tap on the left: back", 10_000) { r.page == 0 }
        val y = d.displayHeight / 2
        d.swipe(d.displayWidth * 4 / 5, y, d.displayWidth / 5, y, 15)
        SendHelpers.waitUntil("a swipe: next page", 10_000) { r.page == 1 }
        SendHelpers.settle()
        var off = -1
        sc.onActivity { off = abs(r.web!!.scrollX - Math.round(r.web!!.rangeX.toDouble().let { x -> (x - r.web!!.width) / r.pages }).toInt()) }
        assertTrue("the page stands exactly: off by $off px", off in 0..2)
        d.swipe(d.displayWidth / 5, y, d.displayWidth * 4 / 5, y, 15)
        SendHelpers.waitUntil("a swipe back", 10_000) { r.page == 0 }

        // ---- the bar: text size, back to closing it by a tap that turns nothing
        tapAt(0.5f)
        panel(ReaderPanel.Bar)
        SendHelpers.settle()
        Shots.take("reader-bar")
        val pages = r.pages
        val larger = ctx.getString(R.string.ctl_text_larger)
        SendHelpers.tapUntil("A+", By.desc(larger), UiSelector().description(larger)) { r.textZoom == 120 }
        SendHelpers.waitUntil("larger text, more pages", 15_000) { r.ready && r.pages > pages }
        tapAt(0.85f)
        panel(ReaderPanel.None)
        assertEquals("the tap only closed the bar", 0, r.page)

        // ---- Chapters, Go to, and the order of Back
        tapAt(0.5f)
        panel(ReaderPanel.Bar)
        press(ctx.getString(R.string.reader_chapters)) { PhoneReaderProbe.panel == ReaderPanel.Chapters }
        SendHelpers.settle()
        Shots.take("reader-chapters")
        d.pressBack()
        panel(ReaderPanel.Bar)
        press(ctx.getString(R.string.reader_chapters)) { PhoneReaderProbe.panel == ReaderPanel.Chapters }
        press("The river") { r.part == 1 }
        ready("chapter 2")
        panel(ReaderPanel.None)
        tapAt(0.5f)
        panel(ReaderPanel.Bar)
        press(ctx.getString(R.string.reader_goto)) { PhoneReaderProbe.panel == ReaderPanel.GoTo }
        SendHelpers.settle()
        Shots.take("reader-goto")
        SendHelpers.waitUntil("the slider", 10_000) { SendHelpers.hasFresh(By.clazz("android.widget.SeekBar")) }
        val slider = d.findObject(By.clazz("android.widget.SeekBar")).visibleBounds
        d.click(slider.left + slider.width() * 6 / 10, slider.centerY())
        SendHelpers.waitUntil("60 % is in chapter 3", 15_000) { r.part == 2 && r.ready }
        d.pressBack()
        panel(ReaderPanel.Bar)
        tapAt(0.5f)
        panel(ReaderPanel.None)

        // ---- turned: other pages, the same place; and back again exactly
        val page = r.page
        val count = r.pages
        val at = r.fraction
        assertTrue("somewhere inside: page $page", page > 0)
        d.setOrientationLeft()
        SendHelpers.waitUntil("laid out for the wide screen", 30_000) { r.ready && r.web?.let { it.width > it.height } == true && r.pages > 0 }
        assertEquals(2, r.part)
        assertEquals("about the same place", at, r.fraction, 0.2f)
        SendHelpers.settle()
        Shots.take("reader-landscape")
        d.setOrientationNatural()
        SendHelpers.waitUntil("upright again, the same page", 30_000) { r.ready && r.web?.let { it.width < it.height } == true && r.pages == count && r.page == page }

        // ---- closed and opened: the same page; Back goes to the folder
        d.pressBack()
        SendHelpers.waitUntil("closed", 10_000) { PhoneReaderProbe.name == null }
        assertEquals(Screen.PcFolder(dir), PhoneNav.screen(sc))
        open("Long book.epub")
        assertEquals(listOf(2, page, 120), listOf(r.part, r.page, r.textZoom))

        // ---- a link: the tap goes where it leads, on whatever third it lies
        sc.onActivity { r.chapter(3, "test") }
        SendHelpers.waitUntil("the page of links", 15_000) { r.part == 3 && r.ready }
        SendHelpers.settle()
        tapAt(0.8f)
        SendHelpers.waitUntil("the link leads to chapter 1", 15_000) { r.part == 0 && r.ready }
        assertFalse("nothing was asked of the network", SendHelpers.logged("why=no_columns"))
        d.pressBack()
        SendHelpers.waitUntil("closed", 10_000) { PhoneReaderProbe.name == null }
    }

    @Test fun aText() = start(dir) { sc ->
        ReaderTime.keepOnMs = 4_000
        open("Long notes.txt")
        assertTrue("in parts: ${r.source.parts}", r.source.parts > 1)
        assertTrue(r.pages > 2)
        assertTrue("the screen stays on", PhoneReaderProbe.keepsScreenOn)
        SendHelpers.waitUntil("not for ever", 15_000) { !PhoneReaderProbe.keepsScreenOn }
        tapAt(0.85f)
        SendHelpers.waitUntil("a touch: on again", 5_000) { PhoneReaderProbe.keepsScreenOn }
        SendHelpers.waitUntil("page 2", 5_000) { r.page == 1 }
        sc.onActivity { r.goTo(100, "test") }
        SendHelpers.waitUntil("the end", 15_000) { r.ready && r.percent == 100 }
        SendHelpers.settle()
        Shots.take("reader-text")
        d.pressBack()
        SendHelpers.waitUntil("closed", 10_000) { PhoneReaderProbe.name == null }
    }

    /** 2.3 Ph59 (D3): Markdown with its headings and lists. */
    @Test fun aMarkdownFile() = start(dir) {
        open("Read me.md")
        SendHelpers.settle()
        Shots.take("reader-markdown")
        assertEquals(listOf(0, 0), listOf(r.part, r.page))
        d.pressBack()
        SendHelpers.waitUntil("closed", 10_000) { PhoneReaderProbe.name == null }
    }

    @Test fun aPdf() = start(docs) { sc ->
        open("report.pdf")
        val p = PhoneReaderProbe.pdf!!
        assertEquals(40, p.count)
        val y = d.displayHeight / 2
        tapAt(0.85f)
        SendHelpers.waitUntil("next page", 10_000) { p.page == 1 }
        d.swipe(d.displayWidth * 4 / 5, y, d.displayWidth / 5, y, 15)
        SendHelpers.waitUntil("a swipe", 10_000) { p.page == 2 }
        for (to in listOf(3, 4, 5)) { // a swipe turns one page, never two (it once counted as a tap as well)
            Thread.sleep(1_000)
            assertEquals("still there", to - 1, p.page)
            d.swipe(d.displayWidth * 4 / 5, y, d.displayWidth / 2, y, 6 + to * 2)
            SendHelpers.waitUntil("page $to", 10_000) { p.page == to }
        }
        Thread.sleep(1_000)
        assertEquals(5, p.page)
        // as in a book: a slow finger turns after a fifth of the page, and not after less
        d.swipe(d.displayWidth * 4 / 5, y, d.displayWidth / 2, y, 100)
        SendHelpers.waitUntil("a slow swipe: page 6", 10_000) { p.page == 6 }
        SendHelpers.settle()
        d.swipe(d.displayWidth * 4 / 5, y, d.displayWidth * 7 / 10, y, 100)
        Thread.sleep(1_000)
        assertEquals("a tenth of the page turns nothing", 6, p.page)
        sc.onActivity { p.goTo(2, "test") }
        SendHelpers.waitUntil("page 2 again", 10_000) { p.page == 2 }
        tapAt(0.15f)
        SendHelpers.waitUntil("back", 10_000) { p.page == 1 }
        SendHelpers.settle()

        // ---- zoom: the bar's button, two fingers, turning goes back to the whole page
        tapAt(0.5f)
        panel(ReaderPanel.Bar)
        SendHelpers.settle()
        Shots.take("reader-pdf-bar")
        press(ctx.getString(R.string.reader_zoom)) { p.zoom!!.scale > 2.4f }
        tapAt(0.5f)
        panel(ReaderPanel.None)
        SendHelpers.settle()
        Shots.take("reader-pdf-zoom")
        val before = p.zoom!!.offsetX
        d.swipe(d.displayWidth / 4, y, d.displayWidth / 2, y, 20)
        SendHelpers.waitUntil("a drag moves the page", 5_000) { p.zoom!!.offsetX > before + 20 }
        assertEquals("and turns nothing", 1, p.page)
        tapAt(0.85f)
        SendHelpers.waitUntil("next page, whole", 10_000) { p.page == 2 && p.zoom!!.scale == 1f }

        // ---- wide: "Full width" reads down the page before it turns
        d.setOrientationLeft()
        SendHelpers.waitUntil("wide", 15_000) { p.canFill && p.viewH < d.displayWidth / 2 }
        SendHelpers.settle()
        tapAt(0.5f)
        panel(ReaderPanel.Bar)
        press(ctx.getString(R.string.reader_full_width)) { p.full }
        d.click(d.displayWidth / 2, d.displayHeight / 2)
        panel(ReaderPanel.None)
        SendHelpers.waitUntil("as wide as the screen", 5_000) { p.zoom!!.scale > 1.5f }
        val top = p.zoom!!.offsetY
        SendHelpers.settle()
        Shots.take("reader-pdf-wide")
        tapAt(0.85f)
        SendHelpers.waitUntil("down the page", 5_000) { p.zoom!!.offsetY < top - 50 }
        assertEquals(2, p.page)
        sc.onActivity { p.goTo(39, "test") }
        SendHelpers.waitUntil("the last page", 10_000) { p.page == 39 }
        assertEquals(100, p.percent)
        d.setOrientationNatural()
        SendHelpers.settle()
        d.pressBack()
        SendHelpers.waitUntil("closed", 10_000) { PhoneReaderProbe.name == null }
        open("report.pdf")
        assertEquals("the kept page", 39, PhoneReaderProbe.pdf!!.page)
    }
}
