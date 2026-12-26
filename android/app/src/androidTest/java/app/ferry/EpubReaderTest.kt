package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.epub.EpubBook
import app.ferry.core.epub.EpubResult
import app.ferry.core.epub.ZipFileAccess
import app.ferry.core.epub.ZipLimitException
import app.ferry.core.epub.ZipLimits
import app.ferry.core.fs.FsLoc
import app.ferry.core.model.ControlRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvStates
import app.ferry.ui.reader.BookLoader
import app.ferry.ui.reader.BookProbe
import app.ferry.ui.reader.BookSession
import app.ferry.ui.reader.OpfParser
import app.ferry.ui.reader.ReaderPages
import app.ferry.ui.reader.tv.TvBookState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Ph30 (T21, design §5.5, M218) on the TV jobs (API 30 TV, API 25 in TV mode, API 28 TV): the EPUB parts with the
 * platform XmlPullParser and ZipFile on each Android level (EPUB 2/3, DRM, lying header, `..` names, DOCTYPE with
 * entities), the reader's WebView settings, an outside URL answered 404 (never fetched), paging across a chapter,
 * text size from the phone, the position saved and restored on reopening, and a book from PC-F's drive checked
 * against the PC's `fs/hash` (S2). Keys come from the phone's control API (no emulator key loss).
 */
@RunWith(AndroidJUnit4::class)
class EpubReaderTest {
    private val pcF get() = Probe.arg("pcF", "10.0.2.2:18771")

    private fun file(bytes: ByteArray): File = File.createTempFile("fixture", ".epub", AppGraph.app.cacheDir).apply { writeBytes(bytes) }

    private fun open(bytes: ByteArray): EpubResult = EpubBook.open(ZipFileAccess(file(bytes)), ZipLimits(), OpfParser)

    @Test
    fun parserFixturesOnThisAndroid() {
        for (v in listOf("2.0", "3.0")) {
            val r = open(EpubFixtures.book(v))
            assertEquals("EPUB $v", "ok", r.logName)
            val b = (r as EpubResult.Ok).book
            assertEquals("Test book $v", b.title)
            assertEquals(3, b.spine.size)
            b.close()
        }
        // DOCTYPE with entities: removed before parsing, the book opens and nothing was expanded.
        val doc = open(EpubFixtures.book(doctype = true))
        assertEquals("doctype", "ok", doc.logName)
        (doc as EpubResult.Ok).book.close()
        // The platform parser itself never resolves an entity it was not given (no DOCTYPE processing).
        val undeclared = OpfParser.opf("""<package xmlns="http://www.idpf.org/2007/opf"><metadata><title>&lol;</title></metadata></package>""")
        Probe.record("epub_undeclared_entity", undeclared?.title ?: "refused (parse_error)")
        assertTrue("$undeclared", undeclared == null || undeclared.title?.contains("lollol") != true)

        val drm = EpubFixtures.book(extra = listOf("META-INF/encryption.xml" to EpubFixtures.encryption("http://www.w3.org/2001/04/xmlenc#aes128-cbc").toByteArray()))
        assertEquals("drm", open(drm).logName)
        val font = EpubFixtures.book(extra = listOf("META-INF/encryption.xml" to EpubFixtures.encryption("http://www.idpf.org/2008/embedding").toByteArray()))
        assertEquals("font obfuscation is not DRM", "ok", open(font).logName)

        val dots = open(EpubFixtures.book(extra = listOf("../evil.xhtml" to "x".toByteArray(), "/abs.css" to "y".toByteArray()))) as EpubResult.Ok
        val s = BookSession("k", dots.book, "dots.epub")
        assertFalse(dots.book.has("../evil.xhtml") || dots.book.has("evil.xhtml") || dots.book.has("abs.css"))
        assertEquals(404, s.respond(ReaderPages.ORIGIN + "../evil.xhtml").statusCode)
        assertEquals(404, s.respond(ReaderPages.ORIGIN + "%2e%2e/evil.xhtml").statusCode)
        assertEquals(404, s.respond("https://example.com/x.png").statusCode)
        assertEquals(404, s.respond("file:///sdcard/x").statusCode)
        val ch = s.respond(s.chapterUrl(0))
        assertEquals(200, ch.statusCode)
        assertEquals(ReaderPages.CSP, ch.responseHeaders["Content-Security-Policy"])
        assertTrue(String(ch.data.readBytes(), Charsets.UTF_8).contains("ferry/reader.css"))
        assertEquals(ReaderPages.CSP, s.respond("https://example.com/x").responseHeaders["Content-Security-Policy"])
        assertEquals(200, s.respond(ReaderPages.ORIGIN + "ferry/reader.css").statusCode)
        s.close()

        // Lying header (M218(3)): never more inflated bytes than declared — the page fails.
        val lying = open(EpubFixtures.lie(EpubFixtures.book(chapters = 2, paragraphs = 200), "OEBPS/text/ch2.xhtml", 10)) as EpubResult.Ok
        val how = try {
            val got = lying.book.read("OEBPS/text/ch2.xhtml")!!
            assertTrue("≤ declared: ${got.size}", got.size <= 10)
            "truncated by ZipFile (${got.size} bytes)"
        } catch (e: ZipLimitException) {
            "failed: ${e.message}"
        }
        Probe.record("epub_lying_header", how)
        val ls = BookSession("l", lying.book, "lying.epub")
        val page = runCatching { ls.chapterHtml(1) }
        assertTrue("the lying page is refused or cut: $page", page.isFailure || page.getOrThrow().size < 200)
        ls.close()

        assertEquals("too_big", open(EpubFixtures.zip(listOf("mimetype" to "application/epub+zip".toByteArray(), "zeros.bin" to ByteArray(12 * 1024 * 1024)))).logName)
        assertEquals("parse_error", open(EpubFixtures.zip(listOf("mimetype" to "application/epub+zip".toByteArray()))).logName)
        Probe.record("epub_fixtures", "ok on API ${android.os.Build.VERSION.SDK_INT}")
    }

    private fun waitReady(what: String, timeoutMs: Long = 20_000) {
        SendHelpers.waitUntil("$what (ready=${TvBookState.ready} msg=${TvBookState.message} result=${BookProbe.result})", timeoutMs) {
            TvBookState.ready || TvBookState.message != null
        }
        assertNull("message: ${TvBookState.message}", TvBookState.message)
    }

    @Test
    fun readerPagesTextSizeAndReopensWhereItWas() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        val key = EpubFixtures.install(EpubFixtures.readingBook())
        LaunchHelpers.launch().use { sc ->
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            val screen = Screen.TvBook("Reading book.epub", "http://10.0.2.2:9/never-fetched.epub", key = key)
            t.push(screen)
            waitReady("book shown")
            assertEquals("ok", BookProbe.result)

            // Design §5.5 WebView settings.
            val st = TvBookState.settings!!
            Probe.record("epub_settings", st)
            assertFalse("JS off", st.js)
            assertFalse("file access off", st.fileAccess)
            assertFalse("content access off", st.contentAccess)
            assertFalse(st.fileFromFile)
            assertFalse(st.universal)
            assertTrue("network blocked", st.blockNetwork)
            assertFalse(st.domStorage)
            assertFalse(st.multipleWindows)
            assertEquals(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW, st.mixedContent)
            assertFalse("not focusable", st.focusable)

            // What the WebView asked for: the chapter and the reader CSS from the book; the outside image is stopped by
            // the CSP before any request, or reaches the interceptor and gets 404 — never a 200, never the network.
            Thread.sleep(1_500)
            val reqs = TvBookState.requests.toList()
            Probe.record("epub_requests", reqs)
            assertTrue(reqs.toString(), reqs.any { it.first.substringBefore('?').endsWith("OEBPS/text/ch1.xhtml") && it.second == 200 })
            assertTrue(reqs.toString(), reqs.any { it.first.endsWith("ferry/reader.css") && it.second == 200 })
            assertTrue(reqs.toString(), reqs.filter { it.first.startsWith("https://example.com/") }.all { it.second == 404 })

            val state = TvStates.hub.snapshot()
            assertEquals("Test book 3.0", state.book?.title)
            assertEquals("text", state.zoom.kind)
            SendHelpers.waitUntil("footer ${TvBookState.footer}", 5_000) { TvBookState.footer == "Chapter 1 · page 1 of ${TvBookState.pages} · 0 %" }
            assertEquals(1, TvStates.hub.snapshot().page?.n)
            assertEquals(TvBookState.pages, TvStates.hub.snapshot().page?.of)
            SendHelpers.settle()
            Shots.take("tv-epub")

            // → pages down chapter 1, then on into chapter 2 (top).
            phone.key("right")
            SendHelpers.waitUntil("paged (fraction ${TvBookState.fraction})", 5_000) { TvBookState.fraction > 0f }
            var n = 0
            while (TvBookState.spine == 0) {
                // A phone-sized screen in TV mode (API 25 job) has ~35 pages per chapter, a 1080p TV ~12.
                check(n++ < 80) { "still in chapter 1 after $n pages (fraction ${TvBookState.fraction})" }
                phone.key("right")
            }
            waitReady("chapter 2")
            assertEquals(1, TvBookState.spine)
            assertEquals(0f, TvBookState.fraction)
            Probe.record("epub_pages_ch1", n)
            // ← at the top of chapter 2 → the end of chapter 1.
            phone.key("left")
            SendHelpers.waitUntil("back in chapter 1", 10_000) { TvBookState.spine == 0 }
            waitReady("chapter 1 end")
            assertEquals("on its last page", TvBookState.pages - 1, TvBookState.page)
            assertEquals(1f, TvBookState.fraction)
            phone.key("right") // the last page: one more is chapter 2 again
            SendHelpers.waitUntil("chapter 2 again", 10_000) { TvBookState.spine == 1 }
            waitReady("chapter 2 again")
            phone.key("right")
            SendHelpers.waitUntil("paged in chapter 2", 5_000) { TvBookState.fraction > 0f }

            // Text size from the phone (Zoom control as "Text size", 0.8–2.0): the nearest of the reader's steps (2.3 D§8.2).
            val a = runBlocking { phone.client.controlV2(ControlRequest(ControlRequest.ZOOM, level = 1.35)) }
            Probe.record("epub_zoom_answer", a)
            SendHelpers.waitUntil("text 140 %", 5_000) { TvBookState.textZoom == 140 }
            // B394: the reader's state reaches the hub on its next composition (a frame after textZoom): wait for it.
            SendHelpers.waitUntil("state zoom 1.4", 5_000) { Math.abs(TvStates.hub.snapshot().zoom.level - 1.4) < 0.001 }
            assertEquals(1.4, TvStates.hub.snapshot().zoom.level, 0.001)
            waitReady("laid out again")
            val savedSpine = TvBookState.spine
            val savedFraction = TvBookState.fraction
            val savedPage = TvBookState.page
            val saved = AppGraph.books.get(key)!!
            Probe.record("epub_saved", saved)
            assertEquals(1, saved.spine)
            assertEquals(140, saved.textZoom)

            // Back closes the reader; reopening restores chapter, place and text size.
            phone.key("back")
            SendHelpers.waitUntil("reader closed", 10_000) { t.screen() !is Screen.TvBook && !TvBookState.isOpen }
            assertTrue(SendHelpers.logged("book event=close"))
            t.push(screen)
            waitReady("reopened")
            assertEquals(savedSpine, TvBookState.spine)
            assertEquals(140, TvBookState.textZoom)
            assertEquals("reopened at the same place", savedFraction, TvBookState.fraction, 0.001f)
            assertEquals("reopened on the same page", savedPage, TvBookState.page)
            assertTrue(SendHelpers.logged("book event=open result=ok"))
            assertTrue(SendHelpers.logged("tap id=book_open"))
            phone.key("back")
            SendHelpers.waitUntil("reader closed again", 10_000) { !TvBookState.isOpen }
        }
    }

    @Test
    fun bookFromThePcIsCheckedAgainstItsHash() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        AppGraph.prefs.manual = HostPort.parse(pcF)
        BookLoader.dir(AppGraph.app.cacheDir).listFiles()?.forEach { it.delete() }
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            val api = (AppGraph.connection.state.value as app.ferry.net.ConnectionState.Connected).api
            val loc = FsLoc("T", listOf("Books", "Sample book.epub"))
            t.push(Screen.TvBook("Sample book.epub", api.absoluteUrl(api.fsFileUrl(loc)), fsLoc = loc))
            waitReady("PC book shown", 60_000)
            assertEquals("ok", BookProbe.result)
            assertTrue("verified", SendHelpers.logged("verify dir=down result=ok"))
            val cached = BookLoader.dir(AppGraph.app.cacheDir).listFiles().orEmpty().map { it.name }
            Probe.record("epub_cache", cached)
            assertTrue(cached.toString(), cached.any { Regex("[0-9a-f]{64}\\.epub").matches(it) })
            assertTrue(cached.toString(), cached.none { it.endsWith(".part") })
            SendHelpers.waitUntil("footer ${TvBookState.footer}", 5_000) { TvBookState.footer?.startsWith("Chapter 1 · page 1 of ") == true }
            t.pop()
            SendHelpers.waitUntil("closed", 10_000) { !TvBookState.isOpen }
        }
    }
}
