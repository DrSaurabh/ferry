@file:Suppress("DEPRECATION")
package app.ferry.proof

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.*
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

const val CSP = "default-src 'none'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'none'; form-action 'none'; base-uri 'none'"
const val BASE = "https://book.ferry.invalid/"

@RunWith(AndroidJUnit4::class)
class PagingTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val layout = InstrumentationRegistry.getArguments().getString("layout") ?: "tv"
    private val api = Build.VERSION.SDK_INT
    private lateinit var act: HostActivity
    private lateinit var w: PagedWeb
    private var extraCss = ""
    private var plainCss = false      // control: the 2.2 way, no columns
    private var dropMeta = false; private var bookMeta: String? = null; private var ourMeta = false
    @Volatile private var finished = 0
    @Volatile private var finishedAt = 0L
    private val asked = CopyOnWriteArrayList<String>()
    private var density = 1f
    private var cssW = 0; private var vw = 0; private var vh = 0
    private val shotDir get() = File(ins.targetContext.filesDir, "shots").apply { mkdirs() }

    private fun out(s: String) = proof("P1|$api|$layout|$s")
    private fun <T> main(f: () -> T): T { var r: T? = null; var e: Throwable? = null
        ins.runOnMainSync { try { r = f() } catch (t: Throwable) { e = t } }; e?.let { throw it }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun now() = SystemClock.uptimeMillis()

    private fun serve(url: android.net.Uri): WebResourceResponse {
        asked += url.toString()
        val hdr = mapOf("Content-Security-Policy" to CSP, "Cache-Control" to "no-store")
        val none = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", hdr, ByteArrayInputStream(ByteArray(0)))
        if (url.host != "book.ferry.invalid") return none
        val n = url.lastPathSegment ?: return none
        val raw = try { ins.targetContext.assets.open("book/$n").use { it.readBytes() } } catch (e: java.io.IOException) { return none }
        val b = when {
            n == "reader.css" && plainCss -> "body{background:#0E1116;color:#E8EDF4;font:22px/1.55 serif;margin:0}".toByteArray()
            n == "reader.css" -> (String(raw) + "\n" + extraCss).toByteArray()
            n.endsWith(".html") && dropMeta -> String(raw).replace(Regex("<meta name=\"viewport\"[^>]*>"), "").toByteArray()
            n.endsWith(".html") && bookMeta != null -> String(raw).replace(Regex("<meta name=\"viewport\"[^>]*>"), "<meta name=\"viewport\" content=\"$bookMeta\">")
                .let { if (ourMeta) it.replace("</head>", "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,minimum-scale=1,maximum-scale=1\"></head>") else it }.toByteArray()
            else -> raw
        }
        val mime = when (n.substringAfterLast('.')) { "css" -> "text/css"; "png" -> "image/png"; else -> "text/html" }
        return WebResourceResponse(mime, "utf-8", 200, "OK", hdr, ByteArrayInputStream(b))
    }

    private fun setUp() {
        act = ins.startActivitySync(Intent(ins.targetContext, HostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as HostActivity
        density = act.resources.displayMetrics.density
        val m = android.util.DisplayMetrics(); act.windowManager.defaultDisplay.getRealMetrics(m)
        val (dw, dh) = if (layout == "tv") 720f to 404f else if (layout == "phone") 379f to 700f else
            (kotlin.math.floor(m.widthPixels / density) - 32) to (kotlin.math.floor(m.heightPixels / density) - 120)
        // round 2: the text area is a whole number of CSS px; its size in px is rounded DOWN (up gives a layout 1 CSS px wider)
        cssW = dw.toInt(); vw = kotlin.math.floor(dw * density + 0.001f).toInt(); vh = kotlin.math.floor(dh * density + 0.001f).toInt()
        main {
            w = PagedWeb(act)
            with(w.settings) {
                javaScriptEnabled = false; allowFileAccess = false; allowContentAccess = false; blockNetworkLoads = true
                domStorageEnabled = false; cacheMode = WebSettings.LOAD_NO_CACHE; textZoom = 100
            }
            w.isFocusable = false
            w.isVerticalScrollBarEnabled = false; w.isHorizontalScrollBarEnabled = false
            w.setBackgroundColor(0xFF0E1116.toInt())
            w.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = serve(r.url)
                override fun onPageFinished(v: WebView, url: String) { finished++; finishedAt = now() }
                override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { out("RENDERER GONE"); return false }
            }
            act.root.addView(w, FrameLayout.LayoutParams(vw, vh, Gravity.CENTER))
        }
        Thread.sleep(1500)
        val ver = Regex("Chrome/([\\d.]+)").find(main { w.settings.userAgentString })?.groupValues?.get(1)
        out("env|WebView $ver|density $density|view ${main { w.width }}x${main { w.height }}|js ${main { w.settings.javaScriptEnabled }}|wide ${main { w.settings.useWideViewPort }}")
    }

    private fun visual(): Long { val t = now(); val l = CountDownLatch(1)
        main { w.postVisualStateCallback(1, object : WebView.VisualStateCallback() { override fun onComplete(id: Long) { l.countDown() } }) }
        return if (l.await(20, TimeUnit.SECONDS)) now() - t else -1 }

    /** Samples the range every 50 ms; returns (ms of the "same twice" rule, value then, final value, trace of changes). */
    private class Settle(val ruleMs: Long, val ruleRange: Int, val last: Int, val trace: String) { val ok get() = ruleRange == last }
    private fun settle(forMs: Long = 2500): Settle {
        val t0 = now(); var prev = -1; var rule = -1L; var rr = -1; var lastSeen = -1; val tr = StringBuilder()
        while (now() - t0 < forMs) {
            val r = main { w.rangeX }
            if (r != lastSeen) { tr.append("${now() - t0}ms:$r "); lastSeen = r }
            if (rule < 0 && r == prev) { rule = now() - t0; rr = r }
            prev = r; Thread.sleep(50)
        }
        return Settle(rule, rr, lastSeen, tr.toString().trim())
    }
    /** Two known column widths (old WebViews: fractional; new ones: rounded up to a px): the one that divides the range wins. */
    private fun pagesOf(range: Int): Int = listOf((cssW + 48.0) * density, kotlin.math.ceil(cssW * density - 0.001) + 48.0 * density)
        .map { p -> val n = Math.round((range - vw) / p); abs(range - vw - n * p) to n.toInt() + 1 }.minByOrNull { it.first }!!.second
    private fun stepOf(range: Int, pages: Int) = if (pages > 1) (range - vw).toDouble() / (pages - 1) else 0.0

    private fun load(url: String, waitMs: Long = 30000): Triple<Long, Long, Settle> {
        val f = finished; val t = now()
        main { w.loadUrl(BASE + url) }
        while (finished == f && now() - t < waitMs) Thread.sleep(10)
        val fin = if (finished == f) -1 else finishedAt - t
        val vis = visual()
        return Triple(fin, vis, settle())
    }

    private class Shot(val px: IntArray, val w: Int, val h: Int, val bmp: Bitmap)
    private fun shot(): Shot {
        val full = ins.uiAutomation.takeScreenshot() ?: screencap() ?: return softShot()
        val loc = IntArray(2); main { w.getLocationOnScreen(loc) }
        val b = Bitmap.createBitmap(full.copy(Bitmap.Config.ARGB_8888, false), loc[0], loc[1], vw, vh)
        val p = IntArray(vw * vh); b.getPixels(p, 0, vw, 0, 0, vw, vh)
        return Shot(p, vw, vh, b)
    }
    private var how = ""
    private fun said(s: String) { if (how != s) { how = s; out("pictures by $s") } }
    /** API 25: UiAutomation gives no picture there. */
    private fun screencap(): Bitmap? = try { ins.uiAutomation.executeShellCommand("screencap -p").use { p ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(p).use { android.graphics.BitmapFactory.decodeStream(it) } }?.also { said("screencap ${it.width}x${it.height}") } } catch (e: Exception) { null }
    private fun softShot(): Shot { said("WebView.draw into a bitmap"); val b = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888)
        main { val c = android.graphics.Canvas(b); c.translate(-w.scrollX.toFloat(), -w.scrollY.toFloat()); w.draw(c) }
        val p = IntArray(vw * vh); b.getPixels(p, 0, vw, 0, 0, vw, vh); return Shot(p, vw, vh, b) }
    private fun ink(c: Int) = abs(Color.red(c) - 0x0E) > 40 || abs(Color.green(c) - 0x11) > 40 || abs(Color.blue(c) - 0x16) > 40
    private fun magenta(c: Int) = Color.red(c) > 200 && Color.green(c) < 80 && Color.blue(c) > 200
    private fun rowInk(s: Shot, y: Int) = (0 until s.w).count { ink(s.px[y * s.w + it]) }
    private fun edge(s: Shot) = rowInk(s, 0) + rowInk(s, 1) + rowInk(s, s.h - 1) + rowInk(s, s.h - 2)
    private fun hasInk(s: Shot) = s.px.any { ink(it) }
    private fun left(s: Shot, f: (Int) -> Boolean): Int { for (x in 0 until s.w) for (y in 0 until s.h) if (f(s.px[y * s.w + x])) return x; return -1 }
    private fun right(s: Shot, f: (Int) -> Boolean): Int { for (x in s.w - 1 downTo 0) for (y in 0 until s.h) if (f(s.px[y * s.w + x])) return x; return -1 }
    /** Picture after the turn; waits until something is drawn and it differs from [old] (3 s at most). */
    private fun drawn(old: Shot?): Pair<Shot, Long> { val t = now(); var s: Shot
        while (true) { Thread.sleep(60); s = shot(); if ((hasInk(s) && (old == null || !s.px.contentEquals(old.px))) || now() - t > 3000) return s to now() - t } }
    private fun save(s: Shot, name: String) = File(shotDir, "$api-$layout-$name.png").outputStream().use {
        Bitmap.createScaledBitmap(s.bmp, s.w / 2, s.h / 2, true).compress(Bitmap.CompressFormat.PNG, 90, it) }
    private fun sample(n: Int, k: Int): List<Int> = if (n <= k) (0 until n).toList() else
        ((0 until 3) + (1..k - 5).map { it * n / (k - 4) } + listOf(n - 2, n - 1)).filter { it in 0 until n }.distinct().sorted()

    private fun chapter(name: String, zoom: Int, shots: Int, savePage: Int = -1, tag: String = name) {
        main { w.settings.textZoom = zoom }
        val (fin, vis, st) = load("$name.html")
        val range = st.last; val pages = pagesOf(range); val step = stepOf(range, pages)
        var bad = 0; var worst = 0; var firstBad = ""
        for (p in 0 until minOf(pages, 250)) {
            val x = (p * step).roundToInt(); main { w.scrollTo(x, 0) }; Thread.sleep(20)
            val got = main { w.scrollX }; if (got != x) { bad++; if (firstBad.isEmpty()) firstBad = "p$p want $x got $got"; worst = maxOf(worst, abs(got - x)) }
        }
        var cut = 0; var blank = 0; var tMax = 0L; var minL = 9999; var minR = 9999; var cutAt = ""; var old: Shot? = null; val sm = sample(pages, shots)
        for (p in sm) {
            main { w.scrollTo((p * step).roundToInt(), 0) }
            val (s, ms) = drawn(old); old = s; tMax = maxOf(tMax, ms)
            if (!hasInk(s)) blank++ else { minL = minOf(minL, left(s, ::ink)); minR = minOf(minR, s.w - 1 - right(s, ::ink)) }
            val e = edge(s); if (e > 0) { cut++; if (cutAt.isEmpty()) { cutAt = "p$p($e px)"; save(s, "CUT-$tag-$zoom-p$p") } }
            if (p == savePage) save(s, "$tag-$zoom-p$p")
        }
        val ch = main { (w.contentHeight * w.scale).toInt() }; val ry = main { w.rangeY }
        out("chapter|$tag|zoom $zoom|finished ${fin}ms|visual +${vis}ms|rule +${st.ruleMs}ms ${if (st.ok) "ok" else "WRONG ${st.ruleRange} then ${st.last}"}|trace ${st.trace}|range $range|pages $pages|step ${"%.3f".format(step)} vs ${(cssW + 48) * density}|scrollX bad $bad worst $worst $firstBad|shots ${sm.size} cut $cut $cutAt blank $blank|ink left>=$minL right>=$minR|draw max ${tMax}ms|contentHeight $ch rangeY $ry view $vh")
    }

    @Test fun t1_chapters() {
        setUp()
        chapter("chapter", 100, 14, 1)
        chapter("chapter", 160, 14, 1)
        chapter("plain", 100, 20)
        chapter("short", 100, 4)
        chapter("rtl", 100, 10, 1)
        chapter("hostile", 100, 14, 1)
        chapter("nested", 100, 8)
        chapter("log", 100, 10)
        chapter("longwords", 100, 10)
        extraCss = "img{opacity:0!important}"; chapter("images", 100, 14)
        extraCss = ""; chapter("images", 100, 5, 1, "images-shown")
        extraCss = "table,td,tr{border-color:transparent!important}"; chapter("tables", 100, 12); extraCss = ""
        dropMeta = true; chapter("chapter", 100, 8, -1, "no-viewport-meta"); dropMeta = false
    }

    /** Control: the 2.2 way (no columns, steps of 0.92 heights) must be found cut by the same detector. */
    @Test fun t2_control() {
        setUp(); plainCss = true
        load("chapter.html"); var cut = 0
        for (i in 0 until 12) { main { w.scrollTo(0, (i * vh * 0.92).toInt()) }; Thread.sleep(300); if (edge(shot()) > 0) cut++ }
        out("control 2.2 scrolling|12 screens, cut $cut"); plainCss = false
    }

    /** A magenta line at the left of each paragraph shows to the pixel where the column starts after a turn. */
    @Test fun t3_ruler() {
        setUp(); extraCss = "p{border-left:4px solid #FF00FF!important}"
        for (z in listOf(100, 200)) {
            main { w.settings.textZoom = z }
            val (_, _, st) = load("plain.html"); val pages = pagesOf(st.last); val step = stepOf(st.last, pages)
            val xs = sample(pages, 14).map { p -> main { w.scrollTo((p * step).roundToInt(), 0) }; Thread.sleep(350); val s = shot(); p to left(s, ::magenta) }
            out("ruler|zoom $z|pages $pages|left edge of the column, by page: $xs")
            // past the end: does the view stay where we put it, and what is in the last column (old page limit)?
            val ch = main { (w.contentHeight * w.scale).toInt() }
            if (ch > vh + 2) {
                val lastX = ((pages - 1) * step).roundToInt(); val got = StringBuilder()
                for (i in 0..3) { val y = (i * vh * 0.92).toInt(); main { w.scrollTo(lastX, y) }; Thread.sleep(400); val s = shot()
                    got.append("y$y->${main { w.scrollX }},${main { w.scrollY }} ink ${hasInk(s)}; "); if (i == 1) save(s, "limit-$z") }
                val end = ch - vh; main { w.scrollTo(lastX, end) }; Thread.sleep(400); val s = shot(); save(s, "limit-end-$z")
                out("page limit|zoom $z|pages $pages|contentHeight $ch rangeY ${main { w.rangeY }}|$got end $end->${main { w.scrollY }} ink ${hasInk(s)}")
            } else out("page limit|zoom $z|not reached at $pages pages")
        }
        extraCss = ""
    }

    private fun mark(): String { Thread.sleep(500); val s = shot(); return if (s.px.any { magenta(it) }) "target visible" else "TARGET NOT VISIBLE" }
    @Test fun t4_jump() {
        setUp()
        extraCss = "#p300,#p20,#p399{background-color:#FF00FF!important}"
        fun report(what: String, st: Settle?) { val r = main { w.rangeX }; val pages = pagesOf(r); val step = stepOf(r, pages); val x = main { w.scrollX }
            out("jump|$what|scrollX $x = page ${"%.4f".format(x / step)} of $pages|off by ${"%.2f".format(x - (x / step).roundToInt() * step)}px|scrollY ${main { w.scrollY }}|${mark()}|${st?.trace ?: ""}") }
        for (z in listOf(100, 160)) {
            main { w.settings.textZoom = z }
            report("fresh load #p300 zoom $z", load("plain.html#p300").third)
            report("fresh load #p399 (last) zoom $z", load("chapter.html").let { load("plain.html#p399").third })
        }
        main { w.settings.textZoom = 100 }
        load("plain.html"); val f = finished; val asks = asked.size
        val t = now(); main { w.loadUrl(BASE + "plain.html#p20") }; var moved = -1L
        while (now() - t < 3000) { if (moved < 0 && main { w.scrollX } != 0) moved = now() - t; Thread.sleep(10) }
        report("same chapter, loadUrl #p20: moved after ${moved}ms, onPageFinished ${finished - f}x, requests ${asked.size - asks}", null)
        main { w.scrollTo(0, 0) }; val f2 = finished; val a2 = asked.size
        main { w.loadUrl(BASE + "plain.html#p20") }; Thread.sleep(3000)
        report("the same #p20 a second time: onPageFinished ${finished - f2}x, requests ${asked.size - a2}", null)
        report("missing id #nothere", load("plain.html#nothere").third)
        extraCss = ""
    }

    /** Jumps many times: how often is one lost, and which way brings the same target a second time? */
    @Test fun t4b_jump_again() {
        setUp(); extraCss = "#p300,#p20,#p399{background-color:#FF00FF!important}"
        fun at(): String { val r = main { w.rangeX }; val n = pagesOf(r); val x = main { w.scrollX }; return if (n < 2) "?" else "%.2f/%d".format(x / stepOf(r, n), n) }
        for (z in listOf(100, 160, 200)) for (id in listOf("p300", "p399")) {
            main { w.settings.textZoom = z }
            val l = (1..6).map { load("chapter.html"); load("plain.html#$id"); at() }
            out("jump x6|fresh #$id zoom $z|$l")
        }
        main { w.settings.textZoom = 160 }
        load("plain.html"); fun go(u: String) { main { w.loadUrl(BASE + u) }; Thread.sleep(1200) }
        go("plain.html#p20"); val a = at(); main { w.scrollTo(0, 0) }; go("plain.html#x"); go("plain.html#p20"); val b = at()
        main { w.scrollTo(0, 0) }; go("plain.html?j=2#p20"); val c = at()
        go("plain.html?j=2#p399"); val d = at(); go("plain.html?j=2#p300"); val e = at()
        out("jump again|#p20 $a|after #x then #p20 $b|new load ?j=2#p20 $c|same chapter #p399 $d|same chapter #p300 $e"); extraCss = ""
    }

    @Test fun t5_zoom() {
        setUp()
        for (name in listOf("chapter", "plain") + if (layout == "tv") listOf("big") else listOf()) {
            main { w.settings.textZoom = 100 }
            var st = load("$name.html").third; val r0 = st.last; val p0 = pagesOf(r0); val page = p0 * 2 / 5; val frac = (page + 0.5) / p0
            main { w.scrollTo((page * stepOf(r0, p0)).roundToInt(), 0) }; Thread.sleep(300); val before = shot()
            for (z in listOf(160, 100, 200, 80, 100)) {
                val t = now(); main { w.settings.textZoom = z }
                var v = -1L; var atCb = -1; val th = Thread { val l = CountDownLatch(1); ins.runOnMainSync { w.postVisualStateCallback(2, object : WebView.VisualStateCallback() { override fun onComplete(id: Long) { v = now() - t; atCb = w.rangeX; l.countDown() } }) }; l.await(9, TimeUnit.SECONDS) }
                th.start(); st = settle(3000); th.join()
                val r = st.last; val n = pagesOf(r); val pg = minOf(n - 1, (frac * n).toInt())
                main { w.scrollTo((pg * stepOf(r, n)).roundToInt(), 0) }; Thread.sleep(400); val s = shot()
                out("zoom|$name|to $z|rule from the change: ${st.ruleMs}ms ${if (st.ok) "ok" else "WRONG ${st.ruleRange} then ${st.last}"}|visual callback ${v}ms range then ${if (atCb == st.last) "new" else "OLD $atCb"}|trace ${st.trace}|pages $n page $pg|edge ink ${edge(s)}" +
                    if (z == 100) "|same range as at first ${r == r0}, same picture ${s.px.contentEquals(before.px)}" else "")
            }
        }
    }

    /** rows of Indian letters and of a tall-line font size mix: letters with marks above and below. */
    @Test fun t6_safety_and_big() {
        setUp(); asked.clear()
        load("unsafe-book-page.html"); Thread.sleep(1500)
        out("unsafe page|title '${main { w.title }}'|asked ${asked.joinToString(" ")}")
        if (layout == "tv") { val (fin, vis, st) = load("big.html", 60000)
            out("big 3 MB|finished ${fin}ms|visual +${vis}ms|rule +${st.ruleMs}ms ${if (st.ok) "ok" else "WRONG ${st.ruleRange} then ${st.last}"}|pages ${pagesOf(st.last)}|trace ${st.trace}|contentHeight ${main { w.contentHeight }}") }
        main { (w.parent as ViewGroup).removeView(w); w.destroy() }
    }

    /** Round 5: any density. Is the column where we scroll to, on every sampled page, and does the last page hold something? */
    @Test fun t7_density() {
        setUp()
        for (z in listOf(100, 200)) { extraCss = "p{border-left:4px solid #FF00FF!important}"
            main { w.settings.textZoom = z }; val (_, _, st) = load("plain.html"); val n = pagesOf(st.last); val step = stepOf(st.last, n)
            val xs = sample(n, 10).map { p -> main { w.scrollTo((p * step).roundToInt(), 0) }; Thread.sleep(350); left(shot(), ::magenta) }
            out("density|$density|text ${cssW} CSS px = $vw px|zoom $z|pages $n|step ${"%.4f".format(step)} vs ${(cssW + 48) * density}|column edge on 10 pages $xs|contentHeight ${main { (w.contentHeight * w.scale).toInt() }} view $vh") }
        extraCss = ""
    }
    @Test fun t8_last_page() {
        setUp()
        for (fix in listOf(false, true)) { extraCss = if (fix) "body>:last-child{margin-bottom:0!important}" else ""; val l = ArrayList<String>()
            for (c in listOf("chapter", "nested", "log", "plain")) for (z in listOf(80, 100, 120, 140, 160, 180, 200)) { main { w.settings.textZoom = z }
                val st = load("$c.html").third; val n = pagesOf(st.last); main { w.scrollTo(((n - 1) * stepOf(st.last, n)).roundToInt(), 0) }; Thread.sleep(500)
                if (!hasInk(shot())) l += "$c@$z p$n" }
            out("last page|${if (fix) "last block without bottom margin" else "as in the prototype"}|of 28 chapters, blank last pages: $l") }
        extraCss = ""
    }
    @Test fun t8_fast_turns() {
        setUp(); main { w.settings.textZoom = 100 }; val st = load("plain.html").third; val n = pagesOf(st.last); val step = stepOf(st.last, n)
        for (gap in listOf(20L, 60L, 200L)) { var miss = 0; var stay = 0; val k = if (gap == 200L) 100 else n - 1
            for (p in 1..k) { val x = (p * step).roundToInt(); main { w.scrollTo(x, 0) }; Thread.sleep(gap)
                if (abs(main { w.scrollX } - x) > 2) { miss++; Thread.sleep(400); if (abs(main { w.scrollX } - x) > 2) stay++ } }
            out("fast turns|one each ${gap}ms|$k turns, wrong place after the turn $miss, still wrong 400 ms later $stay") }
    }
    @Test fun t9_viewport() {
        setUp()
        for (m in listOf("width=1200", "width=600, height=800", "width=1200, initial-scale=0.5", "initial-scale=2", "user-scalable=no, width=320")) for (o in listOf(false, true)) {
            bookMeta = m; ourMeta = o; val st = load("chapter.html").third; val n = pagesOf(st.last)
            main { w.scrollTo((3 * stepOf(st.last, n)).roundToInt(), 0) }; Thread.sleep(400); val s = shot()
            out("viewport tag of the book|$m|ours added after it $o|scale ${main { w.scale }} density $density|range ${st.last} pages $n step ${"%.3f".format(stepOf(st.last, n))}|contentHeight ${main { (w.contentHeight * w.scale).toInt() }} view $vh|edge ink ${edge(s)}") }
        bookMeta = null; ourMeta = false
    }

    /** What is at the end of a chapter, and beyond the page limit of old versions? */
    @Test fun t10_end() {
        setUp(); extraCss = "p:last-child{border-left:4px solid #FF00FF!important}"
        for ((c, z) in listOf("plain" to 160, "plain" to 200, "big" to 100)) {
            main { w.settings.textZoom = z }; val st = load("$c.html", 60000).third; val n = pagesOf(st.last); val step = stepOf(st.last, n)
            val l = (maxOf(0, n - 4) until n).map { p -> main { w.scrollTo((p * step).roundToInt(), 0) }; Thread.sleep(1500); val s = shot(); if (p == n - 1) save(s, "end-$c-$z"); "p$p ink ${hasInk(s)} last paragraph ${s.px.any { magenta(it) }}" }
            val ch = main { (w.contentHeight * w.scale).toInt() }; var v = ""
            if (ch > vh * 1.5) { val lx = ((n - 1) * step).roundToInt()
                for (y in listOf(vh * 92 / 100, ch / 2, ch - vh)) { main { w.scrollTo(lx, y) }; Thread.sleep(1500); val s = shot(); v += "y$y -> ${main { w.scrollX }},${main { w.scrollY }} ink ${hasInk(s)} edge ink ${edge(s)} last paragraph ${s.px.any { magenta(it) }}; " } }
            out("end|$c zoom $z|pages $n|$l|contentHeight $ch view $vh|$v")
        }
        extraCss = ""
    }

    /** WebView 83: the last page of a very long chapter came out blank. Is it lost, late, or cured by an extra column? */
    @Test fun t11_last() {
        setUp(); val mark = "p:last-child{border-left:4px solid #FF00FF!important}"
        for (extra in listOf("", "body::after{content:'';display:block;break-before:column;-webkit-column-break-before:always;height:1px}")) for (z in listOf(100, 120, 130, 140, 200)) {
            extraCss = mark + extra; main { w.settings.textZoom = z }; val st = load("plain.html").third; val n = pagesOf(st.last); val step = stepOf(st.last, n)
            fun go(p: Int, ms: Long): String { main { w.scrollTo((p * step).roundToInt(), 0) }; Thread.sleep(ms); val s = shot(); if (z == 200) save(s, "last-${extra.isNotEmpty()}-$z-${n - p}"); return "ink ${hasInk(s)} last paragraph ${s.px.any { magenta(it) }}" }
            out("last|extra column ${extra.isNotEmpty()}|zoom $z|pages $n|third last: ${go(n - 3, 800)}|second last: ${go(n - 2, 800)}|last: ${go(n - 1, 800)}|after 5 s: ${go(n - 1, 5000)}|away and back: ${go(0, 500).take(0)}${go(n - 1, 1500)}")
        }
        extraCss = ""
        if (api == 28) { main { w.settings.textZoom = 100 }; val st = load("big.html", 60000).third; val n = pagesOf(st.last); val step = stepOf(st.last, n); val ch = main { (w.contentHeight * w.scale).toInt() }
            for (p in listOf(n - 2, n - 1)) for (y in listOf(0, vh * 92 / 100, 5 * vh, ch / 2)) { main { w.scrollTo((p * step).roundToInt(), y) }; Thread.sleep(6000); val s = shot(); save(s, "limit-$p-$y"); out("limit|page $p of $n|y $y -> ${main { w.scrollY }} of $ch|ink ${hasInk(s)}") } }
    }
}
