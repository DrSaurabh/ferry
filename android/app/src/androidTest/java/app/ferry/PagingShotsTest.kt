package app.ferry

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.epub.EpubBook
import app.ferry.core.epub.EpubResult
import app.ferry.core.epub.ZipFileAccess
import app.ferry.core.epub.ZipLimits
import app.ferry.core.reader.PageMath
import app.ferry.probe.Probe
import app.ferry.ui.reader.BookSession
import app.ferry.ui.reader.OpfParser
import app.ferry.ui.reader.PagedReader
import app.ferry.ui.reader.PagedSource
import app.ferry.ui.reader.PagedWebView
import app.ferry.ui.reader.ReaderPages
import app.ferry.ui.reader.TextSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * 2.3 Ph55 (D§8.2): the real reader ([PagedReader]) in the real WebView of this Android, judged by pictures. No page may
 * have ink in its two uppermost or lowest rows (a cut line), none may be empty, every page starts at the left edge, a
 * jump shows its target, larger text and back shows the same picture, an unsafe book reaches nothing. On phones and TVs.
 */
@RunWith(AndroidJUnit4::class)
class PagingShotsTest {
    private val ins = Probe.instrumentation
    private lateinit var sc: ActivityScenario<MainActivity>
    private lateinit var frame: FrameLayout
    private lateinit var area: PageMath.Area
    private var reader: PagedReader? = null
    private val gone = AtomicBoolean(false)
    private val served = CopyOnWriteArrayList<Pair<String, Int>>()

    private fun <T> main(f: () -> T): T {
        var r: Result<T>? = null
        ins.runOnMainSync { r = runCatching(f) }
        return r!!.getOrThrow()
    }

    @Before
    fun launch() {
        SendHelpers.wakeAndUnlock()
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        sc = LaunchHelpers.launch()
        sc.onActivity { a ->
            a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            frame = FrameLayout(a).apply { setBackgroundColor(BACK) }
            a.addContentView(frame, FrameLayout.LayoutParams(-1, -1))
            val m = a.resources.displayMetrics
            val tv = m.widthPixels > m.heightPixels
            // The design's TV text area, else a phone's: 16 dp at the sides, room for the bars above and below.
            val w = if (tv) minOf(720 * m.density, m.widthPixels - 96 * m.density) else m.widthPixels - 32 * m.density
            val h = m.heightPixels - 136 * m.density
            area = PageMath.area(w.toInt(), h.toInt(), m.density)
        }
        Thread.sleep(1_000)
    }

    @After
    fun close() {
        gone.set(true)
        main { reader?.stop("close") }
        reader?.source?.close()
        sc.close()
    }

    private fun open(source: PagedSource): PagedReader {
        main { reader?.stop("close"); frame.removeAllViews() }
        reader?.source?.close()
        served.clear()
        return main {
            val r = PagedReader(source, null, CoroutineScope(SupervisorJob() + Dispatchers.Main), gone)
            reader = r
            r.onServed = { u, s -> served += u to s }
            val w = PagedWebView(frame.context)
            r.attach(w, area)
            frame.addView(w, FrameLayout.LayoutParams(w.layoutParams).apply { gravity = Gravity.CENTER }) // the size is the reader's own
            r
        }.also { ready("opened ${source.title}") }
    }

    private fun session(bytes: ByteArray): BookSession {
        val f = File.createTempFile("pages", ".epub", AppGraph.app.cacheDir).apply { writeBytes(bytes) }
        val r = EpubBook.open(ZipFileAccess(f), ZipLimits(), OpfParser)
        assertEquals("ok", r.logName)
        return BookSession("test-${f.name}", (r as EpubResult.Ok).book, "pages.epub")
    }

    private fun ready(what: String, ms: Long = 60_000) {
        val r = reader!!
        SendHelpers.waitUntil("$what (part ${r.part} page ${r.page}/${r.pages} failed ${r.failed})", ms) { main { r.ready || r.failed != null } }
        assertNull(what, main { r.failed })
    }

    // ---- pictures

    private class Shot(val px: IntArray, val w: Int, val h: Int, val bmp: Bitmap)

    private fun shot(): Shot {
        // API 25 emulators give UiAutomation no picture; `screencap` does.
        val full = ins.uiAutomation.takeScreenshot() ?: ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand("screencap -p")).use { BitmapFactory.decodeStream(it) }
        val at = IntArray(2)
        main { reader!!.web!!.getLocationOnScreen(at) }
        val b = Bitmap.createBitmap(full.copy(Bitmap.Config.ARGB_8888, false), at[0], at[1], area.width, area.height)
        val p = IntArray(area.width * area.height)
        b.getPixels(p, 0, area.width, 0, 0, area.width, area.height)
        return Shot(p, area.width, area.height, b)
    }

    /** Anything drawn but the magenta ruler of the chapter "plain": a paragraph's border runs over the page's edge by right. */
    private fun ink(c: Int) = !magenta(c) && differs(c)
    private fun differs(c: Int) = abs(Color.red(c) - 0x0E) > 40 || abs(Color.green(c) - 0x11) > 40 || abs(Color.blue(c) - 0x16) > 40
    private fun magenta(c: Int) = Color.red(c) > 200 && Color.green(c) < 80 && Color.blue(c) > 200
    private fun hasInk(s: Shot) = s.px.any { ink(it) }
    private fun edge(s: Shot) = listOf(0, 1, s.h - 1, s.h - 2).sumOf { y -> (0 until s.w).count { ink(s.px[y * s.w + it]) } }
    private fun left(s: Shot): Int { for (x in 0 until s.w) for (y in 0 until s.h) if (magenta(s.px[y * s.w + x])) return x; return -1 }

    /** The picture of the page on show: drawn, and another one than [old]. */
    private fun drawn(old: Shot?): Shot {
        val end = System.currentTimeMillis() + 3_000
        while (true) {
            Thread.sleep(80)
            val s = shot()
            if ((hasInk(s) && (old == null || !s.px.contentEquals(old.px))) || System.currentTimeMillis() > end) return s
        }
    }

    private fun save(s: Shot, name: String) {
        val dir = File(Probe.baseDir, "screenshots/${Probe.arg("suite", "probe")}").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { Bitmap.createScaledBitmap(s.bmp, s.w / 2, s.h / 2, true).compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun go(page: Int) {
        val r = reader!!
        main { while (r.page < page) r.next("test"); while (r.page > page) r.prev("test") }
        assertEquals(page, main { r.page })
    }

    private fun sample(n: Int, k: Int): List<Int> =
        if (n <= k) (0 until n).toList() else ((0 until 3) + (1..k - 5).map { it * n / (k - 4) } + listOf(n - 2, n - 1)).filter { it in 0 until n }.distinct().sorted()

    /** Every sampled page of the part on show: drawn, nothing cut; [ruler] = its paragraphs have a line at the left. */
    private fun judge(name: String, shots: Int, ruler: Boolean = false): List<String> {
        val r = reader!!
        val n = main { r.pages }
        val bad = ArrayList<String>()
        var old: Shot? = null
        for (p in sample(n, shots)) {
            go(p)
            val s = drawn(old)
            old = s
            if (!hasInk(s)) { bad += "$name page $p of $n is empty"; save(s, "paging-empty-$name-$p") }
            val e = edge(s)
            if (e > 0) { bad += "$name page $p of $n is cut ($e px)"; save(s, "paging-cut-$name-$p") }
            if (ruler) { val x = left(s); if (x !in -1..1) bad += "$name page $p of $n starts at $x px" }
            if (p == 1) save(s, "paging-$name")
        }
        Probe.record("paging_$name", "pages $n, bad ${bad.size}")
        return bad
    }

    @Test
    fun noPageCutsALineOrIsEmpty() {
        val book = session(PageFixtures.book())
        val r = open(book)
        Probe.record("paging_view", "WebView ${Regex("Chrome/([\\d.]+)").find(main { r.web!!.settings.userAgentString })?.groupValues?.get(1)}, density ${area.density}, text $area")
        assertEquals(PageFixtures.names.map { "Name of $it" }, book.toc.map { it.title })
        val bad = ArrayList<String>()
        PageFixtures.names.forEachIndexed { i, name ->
            main { if (r.part != i || !r.ready) r.chapter(i, "test") }
            Thread.sleep(100)
            ready("chapter $name")
            assertEquals(name, i, main { r.part })
            val n = main { r.pages }
            if (name == "plain") assertTrue("plain has $n pages", n > 20) else if (name != "short") assertTrue("$name has $n pages", n > 2)
            bad += judge(name, if (name == "plain") 14 else 8, ruler = name == "plain")
        }
        // Larger text in one of them.
        main { r.chapter(0, "test") }
        ready("first chapter")
        main { r.setZoom(180, "test") }
        ready("180 %")
        bad += judge("chapter-180", 8)
        assertEquals(emptyList<String>(), bad)
        // The end of a chapter goes on to the next one's first page, and back to the last page.
        val n = main { r.pages }
        go(n - 1)
        main { r.next("test") }
        ready("next chapter")
        assertEquals(listOf(1, 0), main { listOf(r.part, r.page) })
        main { r.prev("test") }
        ready("back")
        assertEquals(listOf(0, n - 1), main { listOf(r.part, r.page) })
    }

    @Test
    fun aTextFileHasPages() {
        val f = File.createTempFile("pages", ".log", AppGraph.app.cacheDir).apply { writeText(PageFixtures.log()) }
        val r = open(TextSession("test-text", f, "worker.log"))
        assertTrue("${main { r.source.parts }} parts", main { r.source.parts } > 3)
        val bad = judge("text", 8)
        main { r.goTo(100, "test") }
        ready("last part")
        assertEquals(100, main { r.percent })
        assertEquals(main { listOf(r.source.parts - 1, r.pages - 1) }, main { listOf(r.part, r.page) })
        assertEquals(emptyList<String>(), bad + judge("text-end", 6))
    }

    /** 2.3 Ph59 (D3, rule 0): Markdown has real pages, too, and what a hostile file writes into it is only text. */
    @Test
    fun aMarkdownFileHasPagesAndReachesNothing() {
        val f = File.createTempFile("pages", ".md", AppGraph.app.cacheDir).apply { writeText(PageFixtures.markdown()) }
        val r = open(TextSession("test-markdown", f, "Notes.md"))
        assertTrue("${main { r.source.parts }} parts", main { r.source.parts } > 1)
        val html = String(r.source.respond(ReaderPages.ORIGIN + r.source.path(0)).data.readBytes())
        assertTrue(html, html.contains("<h2>Part 1</h2>") && html.contains("&lt;script&gt;") && !html.contains("<script"))
        val bad = judge("markdown", 8)
        main { r.goTo(100, "test") }
        ready("last part")
        assertEquals(emptyList<String>(), bad + judge("markdown-end", 6))
        assertEquals("text", main { r.web!!.title })
        Probe.record("paging_markdown_asked", served)
        assertTrue("only the parts and our style sheet: $served", served.all { it.first.startsWith(ReaderPages.ORIGIN) })
        assertEquals("plain text above 5 MB", true, plainAboveTheLimit())
    }

    private fun plainAboveTheLimit(): Boolean {
        val f = File.createTempFile("big", ".md", AppGraph.app.cacheDir)
        try {
            f.outputStream().use { o -> val line = "# a line\n".toByteArray(); repeat(5 * 1024 * 1024 / line.size + 1) { o.write(line) } }
            return TextSession("test-big", f, "Big.md").use { String(it.respond(ReaderPages.ORIGIN + it.path(0)).data.readBytes()).contains("ferry-text") }
        } finally {
            f.delete()
        }
    }

    @Test
    fun jumpsShowTheirTarget() {
        val marks = "#p300,#p20,#p399{background-color:#FF00FF!important}"
        val html = PageFixtures.book() // the long chapter with marked paragraphs
        val s = session(html)
        val plain = String(s.book.read("OEBPS/plain.xhtml")!!).replace("border-left: 4px solid #FF00FF;", "").replace("</style>", "$marks</style>")
        s.close()
        val r = open(session(PageFixtures.book(linkedMapOf("one" to String(plain.toByteArray()), "two" to "<html><head/><body><p id=\"q\">two</p></body></html>"))))
        fun jump(part: Int, id: String): Boolean {
            main { r.open(part, 0f, id, "test") }
            Thread.sleep(50)
            ready("#$id")
            Thread.sleep(500)
            return shot().px.any { magenta(it) }
        }
        for (zoom in listOf(100, 160)) {
            main { r.setZoom(zoom, "test") }
            ready("$zoom %")
            for (id in listOf("p300", "p20", "p399")) assertTrue("#$id at $zoom %", jump(0, id))
            val at = main { r.page }
            assertTrue("the same target again", jump(0, "p399"))
            assertEquals(at, main { r.page })
            main { r.prev("test") }
            assertTrue("away and the same target again", jump(0, "p399"))
            assertEquals(at, main { r.page })
            jump(1, "q")
            assertEquals(listOf(1, 0), main { listOf(r.part, r.page) })
            jump(0, "nothere") // an id that doesn't exist is the start of the chapter
            assertEquals(listOf(0, 0), main { listOf(r.part, r.page) })
        }
    }

    @Test
    fun largerTextAndBackIsTheSamePicture() {
        // WebViews 60 to 68 put at most min(500, height of the view in CSS px) pages into a chapter (B628): a shorter one there.
        val book = if (webViewVersion() in 60..68) PageFixtures.book(linkedMapOf("one" to "<html><head/><body><p>one</p></body></html>", "medium" to PageFixtures.medium())) else PageFixtures.book()
        val r = open(session(book))
        main { r.chapter(1, "test") }
        ready("the long chapter")
        val n = main { r.pages }
        go(n * 2 / 5)
        val page = main { r.page }
        val before = drawn(null)
        for (z in listOf(160, 100, 200, 80, 100)) {
            main { r.setZoom(z, "test") }
            ready("$z %")
            Thread.sleep(500)
            val s = shot()
            if (edge(s) > 0) save(s, "paging-cut-zoom-$z")
            assertEquals("nothing cut at $z % (page ${main { r.page }} of ${main { r.pages }})", 0, edge(s))
            if (z == 100) {
                assertEquals(listOf(n, page), main { listOf(r.pages, r.page) })
                assertTrue("the same picture", s.px.contentEquals(before.px))
            } else assertTrue("about the same place", abs(main { r.page }.toDouble() / main { r.pages } - page.toDouble() / n) < 0.03)
        }
        // Kept and opened again: the same page.
        val kept = AppGraph.books.get(r.source.key)!!
        assertEquals(page, PageMath.pageOf(kept.fraction, n))
    }

    /** CO301: one part that can't be shown; the parts before and after it can still be read, and the place kept is one that was on show. */
    @Test
    fun aPartThatCantBeShownLocksNothing() {
        val f = File.createTempFile("parts", ".txt", AppGraph.app.cacheDir).apply { writeText((1..9_000).joinToString("\n") { "Line $it of a long text" }) }
        val text = TextSession("test-damaged-${f.name}", f, "long.txt")
        assertTrue("${text.parts} parts", text.parts >= 4)
        val bad = object : PagedSource by text {
            override fun check(i: Int) { if (i == 1) throw java.io.IOException("damaged") else text.check(i) }
        }
        val r = open(bad)
        /** As the screens do: after a message the text area is made anew. */
        fun anew(n: Int) {
            SendHelpers.waitUntil("a new text area", 5_000) { main { r.view == n } }
            main {
                frame.removeAllViews()
                val w = PagedWebView(frame.context)
                r.attach(w, area)
                frame.addView(w, FrameLayout.LayoutParams(w.layoutParams).apply { gravity = Gravity.CENTER })
            }
        }
        fun stuck(what: String) = SendHelpers.waitUntil(what, 20_000) { main { r.failed == R.string.reader_part_broken && r.part == 1 } }
        while (main { r.page < r.pages - 1 }) { val p = main { r.page }; main { r.next("test", held = true) }; SendHelpers.waitUntil("turned", 5_000) { main { r.page > p } } }
        main { r.next("test") }
        stuck("the damaged part says so")
        main { r.save("stop") }
        assertEquals("the kept place was on show", 0, AppGraph.books.get(bad.key)!!.spine)
        main { r.next("test") }
        anew(1)
        ready("the part after it")
        assertEquals(2, main { r.part })
        assertEquals(2, AppGraph.books.get(bad.key)!!.spine)
        main { r.prev("test") }
        stuck("back at it")
        main { r.prev("test") }
        anew(2)
        ready("the part before it, at its end")
        assertEquals(listOf(0, true), main { listOf(r.part, r.page == r.pages - 1) })
        main { r.open(1, 0f, null, "test") }
        stuck("by Go to")
        main { r.goTo(100, "test") }
        anew(3)
        ready("Go to leads on")
        assertEquals(text.parts - 1, main { r.part })
    }

    @Test
    fun anUnsafeBookReachesNothing() {
        val r = open(session(PageFixtures.unsafe()))
        Thread.sleep(3_000) // its refresh would have gone by now
        assertEquals("clean", main { r.web!!.title })
        assertEquals(0, main { r.part })
        assertTrue(main { r.web!!.url }!!.startsWith(ReaderPages.ORIGIN))
        Probe.record("paging_unsafe_asked", served)
        val own = served.filter { it.second == 200 }.map { it.first.removePrefix(ReaderPages.ORIGIN).substringBefore('?') }
        assertEquals("only the book's own page and our style sheet", setOf("OEBPS/ch1.xhtml", "ferry/reader.css"), own.toSet())
        assertTrue("everything else 404: $served", served.filter { it.second != 200 }.all { it.second == 404 })
    }

    private fun webViewVersion(): Int = main { WebView(frame.context).run { settings.userAgentString.also { destroy() } } }.let { Regex("Chrome/(\\d+)").find(it)!!.groupValues[1].toInt() }

    /** WebView 69 (API 28, Fire OS 7's level) stops at 2000 pages in a chapter: it is then scrolled as in 2.2. */
    @Test
    fun aChapterBeyondThePageLimitIsScrolled() {
        val version = webViewVersion()
        if (version !in 60..79) return Probe.record("paging_limit", "not tried on WebView $version")
        val r = open(session(PageFixtures.book(linkedMapOf("huge" to PageFixtures.huge(), "two" to "<html><head/><body><p>two</p></body></html>"))))
        main { r.setZoom(200, "test") }
        ready("huge at 200 %")
        assertTrue(SendHelpers.logged("why=no_columns"))
        assertEquals(0, main { r.pages })
        val a = drawn(null)
        main { r.next("test") }
        val b = drawn(a)
        assertTrue("scrolled", hasInk(b) && !b.px.contentEquals(a.px))
        main { r.open(0, 1f, null, "test") }
        ready("its end")
        assertTrue(hasInk(drawn(null)))
        main { r.next("test") }
        ready("the next chapter")
        assertEquals(listOf(1, 1), main { listOf(r.part, r.pages) })
    }

    private companion object {
        val BACK = 0xFF0E1116.toInt()
    }
}
