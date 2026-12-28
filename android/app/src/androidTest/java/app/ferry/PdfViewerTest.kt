package app.ferry

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvStates
import app.ferry.ui.tv.TvZoomEvidence
import app.ferry.ui.reader.tv.TvBookState
import app.ferry.ui.reader.tv.TvDocState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph17b, T8, M3, CP135): PC-D's documents. `three-pages.pdf` from the Documents row → page 1 / 3 rendered;
 * Right → `page.n=2` and the badge "2 / 3"; Menu → Zoom → ⏩ ×2 → the page is rendered again at 2× (the render
 * matrix, not a view scale); 2.3 Ph56: the reading bar, Full width, Go to, the kept page; Back leaves zoom mode, Back → Home. `broken.pdf` → "This PDF can't be shown on the TV".
 */
@RunWith(AndroidJUnit4::class)
class PdfViewerTest {
    @Test
    fun pdfPagesZoomAndBrokenPdf() {
        val t = DocHelpers.launchOnPcD("three-pages.pdf", "broken.pdf") ?: return
        try {
            DocHelpers.open(t, "three-pages.pdf")
            SendHelpers.waitUntil("3 pages, rendered (pages=${TvDocState.pages} renders=${TvDocState.renders})", 20_000) {
                TvDocState.pages == 3 && TvDocState.renders >= 1
            }
            assertEquals("Page 1 of 3", TvDocState.badge)
            val st = TvStates.hub.snapshot()
            assertEquals("doc", st.screen)
            assertEquals(1, st.page?.n)
            assertEquals(3, st.page?.of)
            SendHelpers.settle()
            Shots.take("tv-pdf-page1")

            t.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            SendHelpers.waitUntil("page 2 (badge ${TvDocState.badge})", 5_000) { TvStates.hub.snapshot().page?.n == 2 }
            SendHelpers.waitUntil("badge page 2 of 3", 5_000) { TvDocState.badge == "Page 2 of 3" }

            // 2.3 Ph56 (D§8.3): Full width from the bar; Right goes down the page before it goes on; the place is kept.
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("bar open on ${TvBookState.bar?.focus}", 5_000) { TvBookState.bar?.focus == "pagefit" }
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("full width (scale ${TvDocState.renderedScale})", 5_000) { TvDocState.renderedScale > 1.5f }
            val wide = TvDocState.renderedScale
            SendHelpers.settle()
            Shots.take("tv-pdf-bar")
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("bar closed", 5_000) { TvBookState.bar?.open == false }
            assertTrue("no zoom badge at full width", TvZoomEvidence.badge == null)
            SendHelpers.settle()
            Shots.take("tv-pdf-full-width")
            val top = TvZoomEvidence.offsetY
            t.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            SendHelpers.waitUntil("further down", 5_000) { TvZoomEvidence.offsetY < top }
            assertEquals("still page 2", 2, TvDocState.page)
            var n = 0
            while (TvDocState.page == 2) { check(n++ < 8) { "page 2 never ends" }; t.key(KeyEvent.KEYCODE_DPAD_RIGHT); Thread.sleep(400) }
            assertEquals(3, TvDocState.page)
            SendHelpers.waitUntil("page 3 from its top", 5_000) { TvZoomEvidence.offsetY == top && TvDocState.renderedScale == wide }
            t.key(KeyEvent.KEYCODE_DPAD_LEFT)
            SendHelpers.waitUntil("back on page 2, at its end", 5_000) { TvDocState.page == 2 && TvZoomEvidence.offsetY < 0 }
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
            DocHelpers.open(t, "three-pages.pdf")
            SendHelpers.waitUntil("opened on page 2, full width", 20_000) { TvDocState.page == 2 && TvDocState.renderedScale == wide }
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("bar open", 5_000) { TvBookState.bar?.focus == "pagefit" }
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("whole page", 5_000) { TvDocState.renderedScale == 1f }
            // The bar's Go to: page by page.
            t.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            t.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("Go to", 5_000) { TvBookState.bar?.focus == "goto:1" }
            t.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("page 3", 5_000) { TvDocState.page == 3 }
            t.key(KeyEvent.KEYCODE_DPAD_LEFT)
            SendHelpers.waitUntil("page 2", 5_000) { TvDocState.page == 2 && TvBookState.bar?.open == false }

            // Zoom re-renders the page (M3).
            t.key(KeyEvent.KEYCODE_MENU)
            SendHelpers.waitUntil("menu open", 5_000) { TvMenu.open.value != null }
            assertEquals(listOf("zoom", "wrong", "about"), TvMenu.openItems)
            t.key(KeyEvent.KEYCODE_DPAD_CENTER)
            SendHelpers.waitUntil("zoom mode", 5_000) { TvZoomEvidence.mode }
            val renders = TvDocState.renders
            t.key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            t.key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            SendHelpers.waitUntil("re-rendered at 2× (scale ${TvDocState.renderedScale}, renders ${TvDocState.renders})", 10_000) {
                TvDocState.renderedScale == 2f && TvDocState.renders > renders
            }
            assertEquals(2.0, TvStates.hub.snapshot().zoom.level, 0.01)
            Probe.record("pdf_zoom", "renders $renders → ${TvDocState.renders}; badge ${TvZoomEvidence.badge}")
            SendHelpers.settle()
            Shots.take("tv-pdf-zoomed")
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("zoom mode left", 5_000) { !TvZoomEvidence.mode }
            assertTrue("still on the document", t.screen() is Screen.TvDoc)
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }

            // A broken PDF says so.
            DocHelpers.open(t, "broken.pdf")
            val msg = Probe.context.getString(R.string.tv_doc_pdf_broken)
            SendHelpers.waitUntil("broken PDF message (${TvDocState.message})", 20_000) { TvDocState.message == msg }
            SendHelpers.waitText(msg)
            SendHelpers.settle()
            Shots.take("tv-pdf-broken")
            TvHelpers.pressRemote("back")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
        } finally {
            DocHelpers.close()
        }
    }
}

/** Code audit CO304: one damaged page of three says so in its place; the others are shown, back and forth. */
@RunWith(AndroidJUnit4::class)
class DamagedPageTvTest {
    @Test
    fun theOtherPagesAreShown() {
        val dir = app.ferry.core.cast.ReceivedFiles.dir(Probe.context.filesDir).apply { mkdirs() }
        val f = java.io.File(dir, "damaged.pdf").apply { writeBytes(DamagedPdf.bytes()) }
        val t = DocHelpers.launchOnPcD("three-pages.pdf") ?: return
        try {
            val said = Probe.context.getString(R.string.reader_page_broken)
            fun drawn(page: Int, before: Int) = SendHelpers.waitUntil("page $page drawn (${TvDocState.page}, ${TvDocState.message})", 15_000) {
                TvDocState.page == page && TvDocState.renders > before && TvDocState.message == null }
            t.push(Screen.TvDoc(f.name, f.toURI().toString(), Screen.TvDoc.PDF))
            drawn(1, 0)
            t.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            SendHelpers.waitUntil("page 2 says so", 15_000) { TvDocState.page == 2 && TvDocState.message == said }
            SendHelpers.waitText(said)
            Shots.take("tv-pdf-damaged-page")
            var n = TvDocState.renders
            t.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            drawn(3, n)
            t.key(KeyEvent.KEYCODE_DPAD_LEFT)
            SendHelpers.waitUntil("page 2 again", 15_000) { TvDocState.page == 2 && TvDocState.message == said }
            n = TvDocState.renders
            t.key(KeyEvent.KEYCODE_DPAD_LEFT)
            drawn(1, n)
        } finally {
            DocHelpers.close()
            f.delete()
        }
    }
}

/** Ph17b: PC-D's Documents row (PC-D serves portrait.mp4 + the documents, CP135). */
object DocHelpers {
    private var scenario: androidx.test.core.app.ActivityScenario<MainActivity>? = null
    private var shot = false

    fun launchOnPcD(vararg names: String): TvHelpers? {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        val pcD = Probe.arg("pcD", "10.0.2.2:18770")
        AppGraph.prefs.manual = HostPort.parse(pcD)
        TvHelpers.leaveTouchMode()
        val sc = LaunchHelpers.launch()
        scenario = sc
        SendHelpers.waitUntil("connected to PC-D", 30_000) {
            (AppGraph.connection.state.value as? ConnectionState.Connected)?.api?.base?.toString()?.endsWith(":18770") == true
        }
        val t = TvHelpers(sc)
        t.waitOutbox(*names)
        return t
    }

    fun close() {
        scenario?.close()
        scenario = null
    }

    /** From Home, focuses the Documents card titled [name] (down to the row, then along it) and opens it. */
    fun open(t: TvHelpers, name: String) {
        t.waitFocus("a card focused", 20_000) { t.current != null }
        repeat(4) { if (t.current?.row != "documents") t.press("down") { it != null } }
        check(t.current?.row == "documents") { "no Documents row (${t.describe()})" }
        t.focusFirstInRow()
        repeat(12) {
            if (t.title == name) return@repeat
            val i = t.current!!.index
            t.press("right") { it == app.ferry.ui.tv.RowFocus("documents", i + 1) }
        }
        check(t.title == name) { "no card '$name' in Documents (${t.describe()})" }
        if (!shot) {
            shot = true
            SendHelpers.settle()
            app.ferry.probe.Shots.take("tv-home-documents") // the Documents row (PC-D), plan Ph17b screenshots
        }
        t.ok("document $name") { it is Screen.TvDoc && it.name == name }
    }
}
