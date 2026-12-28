package app.ferry.core.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** 2.3 Ph59 (D3, design §9, rule 0): a Markdown file becomes a few fixed tags around escaped text, whatever is in it. */
class MarkdownTest {
    private val tag = Regex("<(/?)(p|h[1-6]|strong|em|code|pre|blockquote|ul|ol|li|br|hr)( start=\"\\d{1,9}\")?>")

    /** Only the fixed tags, properly inside each other. */
    private fun safe(html: String): String {
        val rest = tag.replace(html, "")
        assertFalse("a tag that isn't ours: ${rest.take(200)}", rest.contains('<') || rest.contains('>') || rest.contains('"'))
        val open = ArrayList<String>()
        for (m in tag.findAll(html)) {
            val (end, name, start) = m.destructured
            if (start.isNotEmpty()) assertEquals("ol", name)
            if (name == "br" || name == "hr") continue
            if (end.isEmpty()) open += name else assertEquals(html.take(300), open.removeAt(open.size - 1), name)
        }
        assertEquals(emptyList<String>(), open)
        return html
    }

    private fun one(md: String) = safe(Markdown.html(md)).replace("\n", "")

    @Test fun whatIsShown() {
        assertEquals("<h1>Title</h1>", one("# Title"))
        assertEquals("<h3>C# notes</h3>", one("### C# notes ###"))
        assertEquals("<p>#hashtag</p>", one("#hashtag"))
        assertEquals("<h1>Big</h1><h2>Small</h2><p>text</p>", one("Big\n===\nSmall\n---\ntext"))
        assertEquals("<p>a <strong>b</strong> <em>c</em> <strong>d</strong> <em>e</em> <strong><em>f</em></strong></p>", one("a **b** *c* __d__ _e_ ***f***"))
        assertEquals("<p>run <code>a * b * c</code> now</p>", one("run `a * b * c` now"))
        assertEquals("<ul><li><p>one</p></li><li><p>two</p><ul><li><p>in <em>two</em></p></li></ul></li></ul>", one("- one\n- two\n  - in *two*"))
        assertEquals("<ol><li><p>a</p></li><li><p>b</p></li></ol><p>after</p>", one("1. a\n2. b\n\nafter"))
        assertEquals("<ol start=\"7\"><li><p>a</p></li></ol>", one("7) a"))
        assertEquals("<blockquote><p>said<strong>so</strong></p><blockquote><p>before</p></blockquote></blockquote>", one("> said\n> **so**\n>\n> > before"))
        assertEquals("<p>one</p><hr><p>two<br>three<br>four</p>", one("one\n\n***\n\ntwo  \nthree\\\nfour"))
        assertEquals("<p>first</p><p>second</p>", one("first\r\n\r\nsecond\r\n"))
        assertEquals("<ul><li><p>a</p><pre><code>x</code></pre></li></ul>", one("- a\n  ```\n  x\n  ```"))
        assertEquals("<pre>| a | b ||---|---|</pre>", one("| a | b |\n|---|---|"))
        assertEquals("", one(""))
    }

    @Test fun codeStaysAsItIs() {
        assertEquals("<pre><code>if (a &lt; b) { **x** }\n\n  # no title\n</code></pre>\n", safe(Markdown.html("```kotlin\nif (a < b) { **x** }\n\n  # no title\n```")))
        assertEquals("<pre><code>a\n</code></pre>\n", safe(Markdown.html("~~~\na")))
        assertEquals("<p>x</p>\n<pre><code>four *spaces*\n</code></pre>\n", safe(Markdown.html("x\n\n    four *spaces*")))
    }

    @Test fun marksThatMeanNothingStay() {
        for (s in listOf("2 * 3 * 4", "snake_case_name and other_one", "a ** b", "**never closed", "a *", "**", "_____x", "`open", "a [link](http://x.example/a_b_c) and ![p](p.png)", "5*"))
            assertEquals("<p>$s</p>", one(s))
        assertEquals("<p>*not* _this_ `or` that</p>", one("\\*not\\* \\_this\\_ \\`or\\` that"))
        assertEquals("marks across each other: never tags across each other", "<p>**a <em>b</em>* c*</p>", one("**a *b** c*"))
    }

    @Test fun aHostileFileIsText() {
        val evil = listOf(
            "<script>alert(1)</script>", "<img src=x onerror=alert(1)>", "<iframe src=\"http://evil.example/\"></iframe>", "[a](javascript:alert(1))",
            "![x](http://evil.example/track.png)", "<http://evil.example>", "\"><svg onload=alert(1)>", "&lt;script&gt;", "<!--", "]]>", "</code></pre><script>",
            "<style>@import url(http://evil.example/x.css)</style>", "<link rel=dns-prefetch href=//evil.example>", "[r]: http://evil.example \"t\"", "\u0000<b>",
        )
        val around = listOf("%s", "# %s", "**%s**", "*%s*", "`%s`", "```\n%s\n```", "```%s\nx\n```", "- %s", "1. %s", "> %s", "| %s |", "    %s", "a\n%s\n===", "\\%s", "> - > **%s", "``` %s", "%s\n---")
        for (e in evil) for (a in around) {
            val h = safe(Markdown.html(a.replace("%s", e)))
            assertTrue(h, h.contains("&lt;") || !e.contains('<') || a.startsWith("```%") || a.startsWith("``` ")) // what follows ``` names the language: left out
        }
        assertEquals("what was escaped in the file is shown escaped", "<p>&amp;lt;b&amp;gt;</p>", one("&lt;b&gt;"))
    }

    @Test fun anyMixIsSafe() {
        val bits = listOf("*", "**", "***", "_", "__", "`", "``", "```", "~~~", "\n", "\n\n", "> ", ">", "- ", "+ ", "1. ", "22) ", "# ", "#", "    ", "\t", " ", "  ", "\\", "<", ">", "&", "\"", "a", "word", "ü", "|", "===", "---", "\r", "</p>", "<b x=\"1\">", "\uD83D\uDCF1")
        val r = Random(59)
        repeat(20_000) {
            val s = (0..r.nextInt(30)).joinToString("") { bits[r.nextInt(bits.size)] }
            val open = if (r.nextInt(4) == 0) Markdown.Fence('`', 3) else null
            try {
                safe(Markdown.html(s, open))
            } catch (e: Throwable) {
                throw AssertionError("for \"${s.replace("\n", "\\n")}\"", e)
            }
        }
    }

    /** Two parts of the largest size of each kind of text that makes a careless converter slow. */
    @Test fun aHostileFileIsNotSlow() {
        val n = 2 * TextParts.MAX
        fun fill(s: String) = s.repeat(n / s.length)
        val slow = listOf("*", "*a ", "**a *b _c __d ", "`", "a`", (1..500).joinToString(" ") { "`".repeat(it) }, "> ", ">", "- ", "1. ", "# ", "#", " ", " \n", "\\", "\\\\", "- a\n", "  - a\n", "    a\n", "a\n", "> a\n", "|", "|\n",
            "```\n", "-", "=\n", "a **b** ", "- - > ", "\t", "_a_", "***a***", "*a**b*", "a* ").map(::fill) + (fill("*a ") + fill("a* ")) + (0..1000).joinToString("\n") { " ".repeat(it % 200) + "- x" }
        for (s in slow) {
            val t = System.nanoTime()
            safe(Markdown.html(s))
            val ms = (System.nanoTime() - t) / 1_000_000
            assertTrue("$ms ms for \"${s.take(12).replace("\n", "\\n")}…\"", ms < 5_000)
        }
    }

    @Test fun aLargeFileInParts() {
        assertNull(Markdown.fenceAfter("a\n```\nb\n```\n", null))
        assertEquals(Markdown.Fence('`', 3), Markdown.fenceAfter("a\n```sh\nb\n", null))
        assertEquals("a shorter one or another mark doesn't end it", Markdown.Fence('~', 4), Markdown.fenceAfter("~~~\n```\n", Markdown.Fence('~', 4)))
        assertNull(Markdown.fenceAfter("x\n~~~~~\n", Markdown.Fence('~', 4)))
        assertEquals("<pre><code># code\n</code></pre>\n<h1>title</h1>\n", safe(Markdown.html("# code\n```\n# title", Markdown.Fence('`', 3))))
        assertNull("not a block: a ` follows", Markdown.fenceAfter("```a``` b\n", null))
    }

    @Test fun theEnding() {
        assertTrue(Markdown.isMarkdown("README.md") && Markdown.isMarkdown("a.b.MD"))
        assertFalse(Markdown.isMarkdown(".md") || Markdown.isMarkdown("a.md.txt") || Markdown.isMarkdown("cmd"))
    }
}
