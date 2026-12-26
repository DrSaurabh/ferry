package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.net.ConnectionState
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.reader.tv.TvBookState
import app.ferry.ui.reader.tv.TvDocState
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3 Ph56 (D§8.1, E3): a book, a text and a PDF of PC-D are in the Continue row and open on the page they were left on. */
@RunWith(AndroidJUnit4::class)
class TvReaderTest {
    @Test
    fun allThreeContinueAtTheirPlace() {
        val t = DocHelpers.launchOnPcD("notes-long.txt", "three-pages.pdf") ?: return
        try {
            val phone = PhoneRemote(t)
            fun turn(n: Int, page: () -> Int) = repeat(n) {
                val before = page()
                phone.key("right")
                SendHelpers.waitUntil("page after $before", 10_000) { page() == before + 1 }
            }
            fun leave() {
                phone.key("back")
                SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome && !TvBookState.isOpen && !TvDocState.isOpen }
            }
            val api = (AppGraph.connection.state.value as ConnectionState.Connected).api
            // The book is in the TV's cache already; its address on the PC is only kept for the Continue row.
            t.push(Screen.TvBook("Pages.epub", api.absoluteUrl("/api/v1/outbox/999/Pages.epub"), key = EpubFixtures.install(PageFixtures.book())))
            SendHelpers.waitUntil("book", 20_000) { TvBookState.ready }
            turn(3) { TvBookState.page }
            leave()
            DocHelpers.open(t, "notes-long.txt")
            SendHelpers.waitUntil("text", 20_000) { TvBookState.ready }
            turn(4) { TvBookState.page }
            leave()
            DocHelpers.open(t, "three-pages.pdf")
            SendHelpers.waitUntil("PDF", 20_000) { TvDocState.pages == 3 && TvDocState.renders >= 1 }
            turn(1) { TvDocState.page - 1 }
            leave()

            fun openContinue(name: String) {
                t.waitFocus("a card focused", 20_000) { t.current != null }
                repeat(6) { if (t.current?.row != "continue") t.press("up") { it != null } }
                check(t.current?.row == "continue") { "no Continue row (${t.describe()})" }
                t.focusFirstInRow()
                repeat(3) {
                    if (t.title == name) return@repeat
                    val i = t.current!!.index
                    t.press("right") { it == app.ferry.ui.tv.RowFocus("continue", i + 1) }
                }
                check(t.title == name) { "'$name' isn't in the Continue row (${t.describe()})" }
                if (name == "Pages.epub") { SendHelpers.settle(); Shots.take("tv-home-continue-documents") }
                phone.key("ok")
            }
            openContinue("Pages.epub")
            SendHelpers.waitUntil("book on page 4 (is ${TvBookState.page + 1})", 20_000) { TvBookState.ready && TvBookState.page == 3 }
            leave()
            openContinue("notes-long.txt")
            SendHelpers.waitUntil("text on page 5 (is ${TvBookState.page + 1})", 20_000) { TvBookState.ready && TvBookState.page == 4 }
            leave()
            openContinue("three-pages.pdf")
            SendHelpers.waitUntil("PDF on page 2 (is ${TvDocState.page})", 20_000) { TvDocState.page == 2 && TvDocState.renders >= 1 }
            assertTrue(SendHelpers.logged("card.ok kind=pdf opened=tv_doc"))
            leave()
        } finally {
            DocHelpers.close()
        }
    }
}
