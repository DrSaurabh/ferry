package app.ferry

import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.child
import app.ferry.core.reader.DocRef
import app.ferry.core.reader.WebPage
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import app.ferry.ui.phone.preview.WebDoc
import app.ferry.ui.phone.preview.WebProbe
import app.ferry.ui.reader.phone.PhoneReaderProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * 2.3 Ph59 (D3, design §9, rule 0): a saved web page on the phone. A page that tries every way out runs no script and asks nobody:
 * a server of this phone listens for it, and the same page in an ordinary WebView does reach that server (so the test can fail).
 */
@RunWith(AndroidJUnit4::class)
class WebPreviewTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val dir = FsLoc("T", listOf("Documents")).child("Reader")

    @Before fun fresh() = AppGraph.docs.clear()

    private fun hostile(at: String) = """<!DOCTYPE html><html><head><meta charset="utf-8"><title>clean</title>
<meta http-equiv="refresh" content="2;url=$at/refresh"><link rel="stylesheet" href="$at/s.css"><link rel="icon" href="$at/i.ico"><link rel="preconnect" href="$at"><link rel="dns-prefetch" href="$at"><link rel="prefetch" href="$at/p"><link rel="preload" as="image" href="$at/pre.png">
<base href="$at/"><script>document.title="ran"; new Image().src="$at/js"; fetch("$at/fetch")</script><script src="$at/x.js"></script>
<style>@import url($at/i.css); @font-face { font-family: f; src: url($at/f.woff) } body { font-family: f; background: url($at/bg.png) } p { height: 40px }</style></head>
<body onload="document.title='onload'"><a href="$at/tapped" ping="$at/ping" style="display:block;height:45vh;background:#cde">A link as high as half the screen</a>
<img src="$at/a.png" onerror="document.title='onerror'"><img srcset="$at/b.png 2x"><picture><source srcset="$at/c.png"><img src="$at/d.png"></picture><img src="rel.png"><img src="file:///system/etc/hosts"><img src="content://media/external/images/media/1">
<iframe src="$at/frame"></iframe><iframe srcdoc="<img src='$at/srcdoc.png'>"></iframe><object data="$at/o"></object><embed src="$at/e"><video src="$at/v.mp4" autoplay poster="$at/poster.png"></video><audio src="$at/a.mp3" autoplay></audio>
<svg width="9" height="9" onload="document.title='svg'"><image href="$at/svg.png" width="9" height="9"/><use href="$at/u.svg#x"/></svg><form action="$at/form"><input type="image" src="$at/in.png"><button autofocus>Send</button></form>
${(1..60).joinToString("") { "<p>Line $it</p>" }}</body></html>"""

    /** What a server of this phone was asked while [f] ran. */
    private fun asked(f: (String) -> Unit): List<String> {
        val got = CopyOnWriteArrayList<String>()
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { srv ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) srv.accept().let { s ->
                        thread(isDaemon = true) {
                            runCatching {
                                s.use {
                                    s.soTimeout = 3_000
                                    got += "(connection)"
                                    s.getInputStream().bufferedReader().readLine()?.let { got += it }
                                    s.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                                }
                            }
                        }
                    }
                }
            }
            f("http://127.0.0.1:${srv.localPort}")
        }
        return got.toList()
    }

    private fun shown(what: String) = SendHelpers.waitUntil("$what is shown", 60_000) {
        check(PhoneReaderProbe.message == null) { "message " + ctx.getString(PhoneReaderProbe.message!!) }
        PhoneReaderProbe.ready
    }

    private fun <T> web(sc: ActivityScenario<MainActivity>, f: (WebView) -> T): T {
        var out: Result<T>? = null
        sc.onActivity { out = runCatching { f(checkNotNull(WebProbe.web) { "no page" }) } }
        return out!!.getOrThrow()
    }

    @Test fun aHostilePageReachesNobody() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            val out = asked { at ->
                val part = AppGraph.docs.newPart().apply { writeText(hostile(at)) }
                val doc = AppGraph.docs.keep(part, DocRef("Hostile.html", part.length(), key = Probe.sha256(part.readBytes())))
                sc.onActivity { it.nav!!.push(Screen.Reader(doc)) }
                shown("the page")
                val s = web(sc) { it.settings.run { listOf(javaScriptEnabled, allowFileAccess, allowContentAccess, !blockNetworkLoads, domStorageEnabled) } }
                assertEquals("script, files, content, network, storage", listOf(false, false, false, false, false), s)
                Thread.sleep(4_000) // its refresh would have gone by now
                Shots.take("web-hostile")

                // ---- a tap on the link, a long press on it, a scroll: nothing opens, nothing is asked
                d.click(d.displayWidth / 2, d.displayHeight * 2 / 5)
                SendHelpers.waitUntil("the tap was on the link", 5_000) { WebProbe.refused.any { it == "$at/tapped" } }
                Thread.sleep(1_000)
                d.swipe(d.displayWidth / 2, d.displayHeight * 2 / 5, d.displayWidth / 2, d.displayHeight * 2 / 5, 200)
                Thread.sleep(1_000)
                assertEquals("app.ferry", d.currentPackageName)
                assertEquals(Screen.Reader(doc), PhoneNav.screen(sc))
                d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 3, 20)
                SendHelpers.waitUntil("it scrolls", 5_000) { web(sc) { it.scrollY } > 0 }
                assertEquals("no script ran", "clean", web(sc) { it.title })
                assertEquals("still the page", WebDoc.ADDRESS, web(sc) { it.url })
                assertEquals("and nothing to go back to", false, web(sc) { it.canGoBack() })
                assertEquals("only the tapped link wanted to go anywhere", setOf("$at/tapped"), WebProbe.refused.toSet())
                Probe.record("web_asked", WebProbe.asked.toList())
                assertTrue("only the page itself was answered: ${WebProbe.asked}", WebProbe.asked.filter { it.second == 200 }.map { it.first }.toSet() == setOf(WebDoc.ADDRESS))
                d.pressBack()
                PhoneNav.waitScreen(sc, PhoneNav.sendRoot, "Back from the page → Send")
            }
            assertEquals("nobody was asked anything", emptyList<String>(), out)

            // ---- the control: an ordinary view with the same page reaches the server and runs its script
            var plain: WebView? = null
            val seen = asked { at ->
                sc.onActivity { a ->
                    plain = WebView(a).apply { settings.javaScriptEnabled = true; webViewClient = WebViewClient() } // without a client Android stops a page that goes on by itself
                    a.addContentView(plain, FrameLayout.LayoutParams(-1, -1))
                    plain!!.loadDataWithBaseURL("$at/", hostile(at), "text/html", "utf-8", null)
                }
                Thread.sleep(8_000)
            }
            sc.onActivity { (plain!!.parent as android.view.ViewGroup).removeView(plain); plain!!.destroy() }
            Probe.record("web_control_asked", seen)
            assertTrue("the control asked: $seen", seen.any { it.contains("/a.png") } && seen.any { it.contains("/js") } && seen.any { it.contains("/refresh") })
        }
    }

    /** Every kind of address behind a link (and a form) that fills the page: a tap opens nothing, here or in another app. */
    @Test fun noLinkLeadsOut() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            val out = asked { at ->
                val full = "style=\"position:fixed;top:0;left:0;width:100%;height:100%;background:#cde\""
                val ways = listOf(
                    "$at/a", "file:///system/etc/hosts", "content://media/external/images/media/1", "intent:$at/i#Intent;action=android.intent.action.VIEW;end",
                    "tel:123", "market://details?id=app.ferry", "javascript:document.title='ran'", "data:text/html,out",
                ).map { it to "<a href=\"$it\" $full>go</a>" } +
                    ("_blank" to "<a target=\"_blank\" href=\"$at/b\" $full>go</a>") +
                    listOf("get", "post").map { "form $it" to "<form action=\"$at/form\" method=\"$it\"><input name=\"a\" value=\"b\"><button $full>go</button></form>" }
                for ((way, body) in ways) {
                    val part = AppGraph.docs.newPart().apply { writeText("<!DOCTYPE html><title>clean</title><body>$body") }
                    val doc = AppGraph.docs.keep(part, DocRef("Way.html", part.length(), key = Probe.sha256(part.readBytes())))
                    sc.onActivity { it.nav!!.push(Screen.Reader(doc)) }
                    shown(way)
                    SendHelpers.settle()
                    d.click(d.displayWidth / 2, d.displayHeight / 2)
                    // Android doesn't tell of a form or a javascript: link; the tap is the same one
                    if (!way.startsWith("form") && !way.startsWith("javascript:")) SendHelpers.waitUntil("$way: the tap was on the link", 5_000) { web(sc) { it.hitTestResult.type } != WebView.HitTestResult.UNKNOWN_TYPE }
                    Thread.sleep(1_000)
                    assertEquals("$way: still Ferry", "app.ferry", d.currentPackageName)
                    assertEquals("$way: still here", Screen.Reader(doc), PhoneNav.screen(sc))
                    assertEquals("$way: still the page", listOf(WebDoc.ADDRESS, "clean", false), web(sc) { listOf(it.url, it.title, it.canGoBack()) })
                    assertEquals("$way: nothing else was answered", listOf(WebDoc.ADDRESS), WebProbe.asked.filter { it.second == 200 }.map { it.first })
                    Probe.record("web_way", "$way: wanted ${WebProbe.refused.toList()}")
                    d.pressBack()
                    PhoneNav.waitScreen(sc, PhoneNav.sendRoot, "Back from $way → Send")
                }
            }
            assertEquals("nobody was asked anything", emptyList<String>(), out)
        }
    }

    @Test fun aPageOfThePc() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { PcExplorer.openDeep(it.nav!!, dir) }
            SendHelpers.waitUntil("$dir listed", 20_000) { PcProbe.loc == dir && PhoneNav.screen(sc) == Screen.PcFolder(dir) }
            SendHelpers.tapUntil("Page.html", By.text("Page.html"), UiSelector().text("Page.html")) { PhoneReaderProbe.name == "Page.html" }
            shown("the page")
            SendHelpers.waitText(ctx.getString(R.string.web_plain))
            SendHelpers.settle()
            Shots.take("web-page")
            assertTrue("text in its full size: ${web(sc) { @Suppress("DEPRECATION") it.scale }}", web(sc) { @Suppress("DEPRECATION") it.scale } > ctx.resources.displayMetrics.density * 0.9f)
            assertTrue("larger than the screen", web(sc) { it.canScrollVertically(1) })
            val save = ctx.getString(R.string.pc_save)
            assertTrue("it can be saved", SendHelpers.hasFresh(By.desc(save)))
            assertFalse("not on the TV", SendHelpers.hasFresh(By.desc(ctx.getString(R.string.show_on_tv))))
            val back = ctx.getString(R.string.back)
            SendHelpers.tapUntil("the page's ←", By.desc(back), UiSelector().description(back)) { PhoneReaderProbe.name == null }
            assertEquals(Screen.PcFolder(dir), PhoneNav.screen(sc))
            assertEquals("offered again", listOf("Page.html"), AppGraph.docs.list().map { it.name })
            assertTrue(SendHelpers.logged("preview event=open kind=web"))

            // ---- above 10 MB: as text
            val part = AppGraph.docs.newPart().apply {
                outputStream().use { o -> val line = "<p>one line of a very long page</p>\n".toByteArray(); repeat((WebPage.MAX_BYTES / line.size).toInt() + 1) { o.write(line) } }
            }
            val big = AppGraph.docs.keep(part, DocRef("Big.html", part.length(), key = Probe.sha256(part.readBytes())))
            sc.onActivity { it.nav!!.push(Screen.Reader(big)) }
            shown("the text")
            assertNotNull("in the reader", PhoneReaderProbe.reader)
            d.pressBack()
            SendHelpers.waitUntil("closed", 10_000) { PhoneReaderProbe.name == null }
        }
    }
}
