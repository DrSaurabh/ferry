package app.ferry

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.util.Random

/**
 * 2.3 Ph55: the chapters the page turning was proven with (`docs/design/v2.3/prototypes/make_fixtures.py`, invented
 * text), as one EPUB. Pictures and table lines are invisible here: only cut letters may leave ink on a page's edge.
 */
object PageFixtures {
    private val words = "the ferry crosses a quiet river before dawn and every lamp along the pier answers with its own small light while passengers sleep under blankets".split(' ')
    private val arabic = "كانت العبارة تعبر النهر بهدوء قبل الفجر وكل مصباح على الرصيف يجيب بضوئه الصغير".split(' ')

    private class Text(seed: Long) {
        val r = Random(seed)
        fun sentence(n: Int = 8 + r.nextInt(15)) = (1..n).joinToString(" ") { words[r.nextInt(words.size)] }.replaceFirstChar { it.uppercase() } + "."
        fun para(k: Int = 1 + r.nextInt(9)) = (1..k).joinToString(" ") { sentence() }
        fun ps(n: Int, from: Int = 0) = (from until from + n).joinToString("") { "<p id=\"p$it\">${para()}</p>" }
    }

    private fun doc(body: String, css: String = "", html: String = "", viewport: String = "") =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"$html><head><title/>$viewport<style>$css</style></head><body class=\"b\">$body</body></html>"

    private fun png(w: Int, h: Int): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(b).drawColor(Color.rgb(200, 90, 40))
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray()
    }

    /** Long enough that the page limit of WebView 69 (2000 pages) is met on the smallest view. */
    fun huge(): String = Text(5).let { t -> doc("<h1>Huge</h1>" + t.ps(5_200)) }

    /** Below 404 pages at 200 % on a TV: the page limit of WebViews 60 to 68 (B628). */
    fun medium(): String = Text(7).let { t -> doc("<h1>Medium</h1>" + t.ps(120)) }

    val names = listOf("chapter", "plain", "short", "longwords", "images", "tables", "rtl", "hostile", "nested", "viewport")

    private fun chapters(): Map<String, String> {
        val t = Text(7)
        val images = buildString {
            for (i in 0 until 60) {
                append("<p id=\"p$i\">${t.para()}</p>")
                if (i % 12 == 3) append("<img src=\"tall.png\" alt=\"\"/>")
                if (i % 12 == 7) append("<figure><img src=\"wide.png\" alt=\"\"/><figcaption>A caption</figcaption></figure>")
                if (i % 12 == 9) append("<p>${t.para(1)} <img src=\"small.png\" alt=\"\"/> ${t.para(1)}</p>")
                if (i % 15 == 10) append("<h2>${t.sentence(5)}</h2>")
            }
        }
        fun table(rows: Int, cols: Int, n: Int) = "<table border=\"1\">" + (1..rows).joinToString("") { "<tr>" + (1..cols).joinToString("") { "<td>${t.sentence(n)}</td>" } + "</tr>" } + "</table>"
        return mapOf(
            "chapter" to doc("<h1>Chapter Two</h1>" + t.ps(45)),
            "plain" to doc("<h1>Chapter One</h1>" + t.ps(400), css = "p { border-left: 4px solid #FF00FF; }"),
            "short" to doc("<h1>Short</h1><p>${t.para(2)}</p>"),
            "longwords" to doc((1..25).joinToString("") { "<p>${t.para(2)} ${"Donaudampfschiff".repeat(12)} ${t.para(2)} https://example.invalid/${"a1b2".repeat(60)}</p>" }),
            "images" to doc(images, css = "img { opacity: 0 }"),
            "tables" to doc((1..6).joinToString("") { "<p>${t.para()}</p>" + table(14, 3, 6) + table(6, 12, 3) }, css = "table, td, tr { border-color: transparent !important }"),
            "rtl" to doc((1..60).joinToString("") { "<p>" + (0..20 + t.r.nextInt(100)).joinToString(" ") { arabic[t.r.nextInt(arabic.size)] } + ".</p>" }, html = " dir=\"rtl\" xml:lang=\"ar\""),
            "hostile" to doc(
                "<div class=\"wrap\">" + (0 until 100).joinToString("") { "<p class=\"k${it % 5}\">${t.para()}</p>" } + "<div class=\"fx\">" + (1..6).joinToString("") { "<div>${t.para(2)}</div>" } + "</div></div>",
                css = "body{margin:5%;height:300px;overflow:hidden;font-size:9pt;background:white} body.b{margin:30px !important;padding:20px !important;column-width:100px !important;height:200px !important}" +
                    ".wrap{position:absolute;left:-40px;width:1400px;height:900px;overflow:auto;column-count:2}.k1{line-height:11px;font-size:20px}.k2{font-size:2.4em;line-height:1}" +
                    ".k3{position:relative;top:13px;margin:0 0 37px 90px}.k4{float:left;width:50%}.fx{display:flex}",
            ),
            "nested" to doc("<div>".repeat(30) + t.ps(60) + "</div>".repeat(30)),
            "viewport" to doc("<h1>Zoomed</h1>" + t.ps(20), viewport = "<meta name=\"viewport\" content=\"width=1200, initial-scale=2\"/>"),
        )
    }

    fun book(chapters: Map<String, String> = chapters()): ByteArray {
        val opf = buildString {
            append("""<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Pages</dc:title></metadata><manifest>""")
            chapters.keys.forEach { append("""<item id="$it" href="$it.xhtml" media-type="application/xhtml+xml"/>""") }
            append("""<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest><spine>""")
            chapters.keys.forEach { append("""<itemref idref="$it"/>""") }
            append("</spine></package>")
        }
        val nav = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol>""" +
            chapters.keys.joinToString("") { """<li><a href="$it.xhtml">Name of $it</a></li>""" } + "</ol></nav></body></html>"
        return EpubFixtures.zip(
            listOf(
                "mimetype" to "application/epub+zip".toByteArray(), "META-INF/container.xml" to EpubFixtures.CONTAINER.toByteArray(),
                "OEBPS/content.opf" to opf.toByteArray(), "OEBPS/nav.xhtml" to nav.toByteArray(),
                "OEBPS/tall.png" to png(300, 2400), "OEBPS/wide.png" to png(2400, 500), "OEBPS/small.png" to png(60, 40),
            ) + chapters.map { (n, s) -> "OEBPS/$n.xhtml" to s.toByteArray() },
        )
    }

    /** `unsafe-book-page.html` of the design: every way out of the book it can think of. */
    fun unsafe(): ByteArray = book(
        linkedMapOf(
            "ch1" to """<!DOCTYPE html><html><head><meta charset="utf-8"/><title>clean</title><meta http-equiv="refresh" content="1;url=http://127.0.0.1:1/r"/>
<script>document.title="PWN-inline"</script><script src="/evil.js"></script><link rel="stylesheet" href="http://127.0.0.1:1/x.css"/><link rel="prefetch" href="http://127.0.0.1:1/p"/><link rel="preconnect" href="http://127.0.0.1:1"/></head>
<body onload="document.title='PWN-onload'"><img src="nope.png" onerror="document.title='PWN-onerror'"/><img src="http://127.0.0.1:1/t.gif"/><img src="file:///system/etc/hosts"/><img src="content://media/external/images/media/1"/><iframe src="http://127.0.0.1:1/f"></iframe><object data="http://127.0.0.1:1/o"></object>
<style>@import url(http://127.0.0.1:1/i.css); p{background:url(http://127.0.0.1:1/bg.png)}</style><svg onload="document.title='PWN-svg'"><image href="http://127.0.0.1:1/s.png"/></svg><video src="http://127.0.0.1:1/v.mp4" autoplay="autoplay"></video><p>x</p></body></html>""",
            "ch2" to doc("<p>second</p>"),
        ),
    )

    /** 2.3 Ph59: a Markdown file of several parts with everything Ferry shows, and things that want to reach out. */
    fun markdown(): String = Text(11).let { t ->
        "# The ferry\n\n![pixel](https://tracker.invalid/p.png) <img src=\"https://tracker.invalid/q.png\"> <script>document.title='ran'</script>\n" +
            "<link rel=\"stylesheet\" href=\"https://tracker.invalid/s.css\"> <meta http-equiv=\"refresh\" content=\"0;url=https://tracker.invalid/\">\n\n" +
            (1..60).joinToString("\n") { n ->
                "## Part $n\n\n${t.para()} **${t.sentence()}** and *${t.sentence()}* with `code $n`.\n\n- ${t.sentence()}\n  1. ${t.sentence()}\n  2. ${t.sentence()}\n- ${t.sentence()}\n\n" +
                    "> ${t.para()}\n\n```\nif (a < b) {\n    ${t.sentence()}\n}\n```\n\n| Day | Time |\n|-----|------|\n| Mon | 7:15 |\n"
            }
    }

    /** A log file as a text: 5000 lines, some longer than the view. */
    fun log(): String = Text(9).let { t -> (0 until 2_000).joinToString("") { "%07d 2026-01-01 12:00:%02d INFO worker %s\n".format(java.util.Locale.US, it, it % 60, t.sentence(2 + t.r.nextInt(38))) } }
}
