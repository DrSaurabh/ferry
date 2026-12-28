package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.player.ResumeRule
import app.ferry.probe.Probe
import app.ferry.ui.common.InstallFlow
import app.ferry.ui.nav.Screen
import app.ferry.ui.overlay.OverlayHost
import app.ferry.ui.tv.CastSinkImpl
import app.ferry.ui.tv.TvMenu
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite, CP236 [PO211/PO212] (H185), from Ph22b: one table, one row per TV screen and overlay. Each row opens its
 * screen with the phone's control-API keys (as the phone sends them), presses the row's keys and checks that every
 * focusable it lists got the focus at least once, that the keys were logged `key … src=phone focus=<name>`, and
 * the Back result of that screen (M233). Later TV phases add their rows here.
 *
 * Not a row: "PC not found" (needs the PC gone: TvPcNotFoundTest) and the download overlay `tv_install`, which is
 * only open while Test.apk downloads (about a second on CI); its key path is the same FerryOverlay as
 * `install_allow`, and OverlayKeysTest checks that it was shown.
 */
@RunWith(AndroidJUnit4::class)
class TvReachabilityTest {
    /** What a row needs: the helpers and the phone. */
    class Ctx(val t: TvHelpers, val phone: PhoneRemote, val resumeKey: String)

    /**
     * [open] shows the screen (from the TV home, the first card focused); [focus] = the `focus=` name its keys log;
     * [keys] are pressed in order and [reached] (after each key) names what has the focus now; [expect] must all have
     * been reached; [back] = the phone's Back result, checked by [backDone].
     */
    class Row(
        val name: String,
        val focus: String,
        val keys: List<String>,
        val expect: Set<String>,
        val reached: (Ctx) -> String?,
        val backResult: String,
        val open: (Ctx) -> Unit,
        val backDone: (Ctx) -> Boolean,
        /** Ph29a: after [backDone], back to the TV home (a mode's Back leaves the mode, not the player). */
        val leave: (Ctx) -> Unit = {},
    )

    /** Ph29a: the player (big.mp4), then Menu › [item] picked with the phone's keys. */
    private fun playerMenuItem(c: Ctx, item: String) {
        AppGraph.resume.remove(c.resumeKey)
        toRow(c, "videos", "big.mp4")
        c.phone.key("ok")
        SendHelpers.waitUntil("player", 15_000) { c.t.screen() is Screen.TvPlayer && c.phone.top() == null }
        c.phone.key("menu"); SendHelpers.waitUntil("menu", 5_000) { TvMenu.open.value != null }
        repeat(TvMenu.openItems.indexOf(item)) { c.phone.key("down") }
        check(TvMenu.openItems.getOrNull(TvMenu.selected.value) == item) { "menu row $item not selected (${TvMenu.selected.value})" }
        c.phone.key("ok")
    }

    private fun openBook(c: Ctx) {
        AppGraph.books.clear()
        val key = EpubFixtures.install(EpubFixtures.readingBook())
        c.t.push(Screen.TvBook("Reading book.epub", "http://10.0.2.2:9/never-fetched.epub", key = key))
        SendHelpers.waitUntil("book page shown", 20_000) { app.ferry.ui.reader.tv.TvBookState.ready }
    }

    private fun leavePlayer(c: Ctx) {
        c.phone.key("back")
        SendHelpers.waitUntil("player closed, home", 10_000) { onHome(c) }
    }

    private fun onHome(c: Ctx) = c.t.screen() is Screen.TvHome && CastSinkImpl.show.value == null && c.phone.top() == null &&
        TvMenu.open.value == null && !TvMenu.about.value

    private fun toRow(c: Ctx, row: String, title: String? = null) {
        val t = c.t
        t.waitFocus("a card focused", 20_000) { t.current != null }
        var n = 0
        while (t.current?.row != row) {
            check(n++ < 5) { "no $row row (${t.describe()})" }
            val r = t.current?.row
            c.phone.key("down")
            t.waitFocus("below $r") { t.current?.row != r }
        }
        if (title != null) {
            repeat(12) {
                if (t.title == title) return
                val i = t.current!!.index
                c.phone.key("right")
                t.waitFocus("right of $i") { t.current?.index != i }
            }
            check(t.title == title) { "no '$title' in $row" }
        }
    }

    private fun rows(): List<Row> = listOf(
        Row(
            // B256: as many Ups as Downs that can move. With 3 rows (the Documents row may not have arrived yet) a
            // third Down stays on Apps and a third Up left the list for the update banner above it, so every later
            // row's "a card focused" timed out. Two each way ends on the first card with 3 or more rows.
            "tv_home", "tv_home", listOf("down", "down", "up", "up"), setOf("pc", "videos", "photos"), // Ph28a: PC row first
            reached = { it.t.current?.row }, backResult = "(last row: leaves Ferry — not pressed here)",
            open = {}, backDone = { true },
        ),
        Row(
            "tv_menu", "tv_menu", listOf("down", "up"), setOf("wrong", "about"),
            reached = { TvMenu.openItems.getOrNull(TvMenu.selected.value) }, backResult = "menu closed, home",
            open = { c -> c.phone.key("menu"); SendHelpers.waitUntil("menu", 5_000) { TvMenu.open.value != null } },
            backDone = { c -> onHome(c) },
        ),
        Row(
            // 2.3 Ph53, noted there: This TV's name, the last item of the Home menu.
            "tv_name", "tv_name", listOf("down", "up"), setOf("tv_name.default", "tv_name.type"),
            reached = { OverlayHost.focusedButton }, backResult = "names closed, home",
            open = { c ->
                c.phone.key("menu"); SendHelpers.waitUntil("menu", 5_000) { TvMenu.open.value != null }
                repeat(TvMenu.openItems.indexOf("name")) { c.phone.key("down") }
                c.phone.key("ok")
                SendHelpers.waitUntil("the names", 5_000) { c.phone.top() == "tv_name" && OverlayHost.focusedButton == "tv_name.type" }
            },
            backDone = { c -> onHome(c) && app.ferry.ui.tv.TvName.shown.value == app.ferry.ui.tv.TvName.Shown.No },
        ),
        Row(
            // 2.3 Ph54: Menu on a card of From other devices, "Send this file to…": the devices, then Cancel.
            "tv_send", "tv_send", listOf("down", "down", "down", "down", "up"), setOf("tv_send.cancel", "tv_send.device"),
            reached = { OverlayHost.focusedButton }, backResult = "list closed, nothing sent, home",
            open = { c ->
                val dir = app.ferry.core.cast.ReceivedFiles.dir(Probe.context.filesDir).apply { mkdirs() }
                java.io.File(dir, "reach.txt").writeText("A copy on this TV\n")
                app.ferry.ui.tv.TvCopy.kept.value++
                SendHelpers.waitUntil("the row is there", 10_000) { app.ferry.ui.tv.TvReceived.entries(Probe.context).isNotEmpty() }
                SendHelpers.settle()
                toRow(c, "phones")
                c.phone.key("menu"); SendHelpers.waitUntil("menu", 5_000) { TvMenu.open.value != null }
                check(TvMenu.openItems.first() == "send_file") { "${TvMenu.openItems}" }
                c.phone.key("ok")
                SendHelpers.waitUntil("the devices", 10_000) { c.phone.top() == "tv_send" && OverlayHost.focusedButton == "tv_send.device" }
            },
            backDone = { c -> onHome(c) && app.ferry.ui.tv.TvSend.bar.value == null && c.t.current?.row == "phones" },
            leave = { c ->
                app.ferry.core.cast.ReceivedFiles.dir(Probe.context.filesDir).deleteRecursively()
                app.ferry.ui.tv.TvCopy.kept.value++
                SendHelpers.waitUntil("the card is gone, the focus on another one", 10_000) { app.ferry.ui.tv.TvSend.focused == null && c.t.current?.row.let { r -> r != null && r != "phones" } }
            },
        ),
        Row(
            "tv_about", "tv_about", listOf("right", "down"), setOf("about"),
            reached = { if (TvMenu.about.value) "about" else null }, backResult = "About closed, home",
            open = { c ->
                c.phone.key("menu"); SendHelpers.waitUntil("menu", 5_000) { TvMenu.open.value != null }
                c.phone.key("down"); c.phone.key("ok")
                SendHelpers.waitUntil("About", 5_000) { TvMenu.about.value }
            },
            backDone = { c -> onHome(c) },
        ),
        Row(
            "tv_resume", "tv_resume", listOf("down", "up"), setOf("tv_player.resume", "tv_player.start_over"),
            reached = { OverlayHost.focusedButton }, backResult = "back to the list, saved position unchanged",
            open = { c ->
                AppGraph.resume.save(c.resumeKey, 45_000, 600_000)
                toRow(c, "videos", "big.mp4")
                c.phone.key("ok")
                SendHelpers.waitUntil("Resume?", 15_000) { c.phone.top() == "tv_resume" && OverlayHost.focusedButton != null }
            },
            backDone = { c -> onHome(c) && AppGraph.resume.get(c.resumeKey)?.posMs == 45_000L },
        ),
        Row(
            "tv_player", "tv_player", listOf("right"), emptySet(),
            reached = { null }, backResult = "player closed, home",
            open = { c ->
                AppGraph.resume.remove(c.resumeKey)
                toRow(c, "videos", "big.mp4")
                c.phone.key("ok")
                SendHelpers.waitUntil("player", 15_000) { c.t.screen() is Screen.TvPlayer && c.phone.top() == null }
            },
            backDone = { c -> onHome(c) },
        ),
        Row(
            // Ph29a (M228): Menu › Frame by frame; → steps one frame; Back leaves frame mode (the player stays).
            "tv_player_frame", "tv_player", listOf("right"), setOf("frame"),
            reached = { if (app.ferry.ui.tv.TvPlayerState.host?.frameMode?.value == true) "frame" else null },
            backResult = "frame mode left, player stays",
            open = { c ->
                playerMenuItem(c, "frame")
                SendHelpers.waitUntil("frame mode", 5_000) { app.ferry.ui.tv.TvPlayerState.host?.frameMode?.value == true }
            },
            backDone = { c -> app.ferry.ui.tv.TvPlayerState.host?.frameMode?.value == false && c.t.screen() is Screen.TvPlayer },
            leave = { c -> leavePlayer(c) },
        ),
        Row(
            // Ph29a: Menu › Zoom on the player; arrows pan; Back leaves zoom mode (the player stays).
            "tv_player_zoom", "tv_player", listOf("right"), setOf("zoom"),
            reached = { if (app.ferry.ui.tv.TvZoomEvidence.mode) "zoom" else null },
            backResult = "zoom mode left, player stays",
            open = { c ->
                playerMenuItem(c, "zoom")
                SendHelpers.waitUntil("zoom mode", 5_000) { app.ferry.ui.tv.TvZoomEvidence.mode }
            },
            backDone = { c -> !app.ferry.ui.tv.TvZoomEvidence.mode && c.t.screen() is Screen.TvPlayer },
            leave = { c -> leavePlayer(c) },
        ),
        Row(
            "tv_viewer", "tv_viewer", listOf("right", "left"), emptySet(),
            reached = { null }, backResult = "viewer closed, home",
            open = { c ->
                toRow(c, "photos")
                c.phone.key("ok")
                SendHelpers.waitUntil("viewer", 15_000) { c.t.screen() is Screen.TvViewer }
            },
            backDone = { c -> onHome(c) },
        ),
        Row(
            // Ph28a (X4): the explorer's places list (PC-T: the inbox and outbox links); Back at the top → home.
            "tv_explorer", "tv_explorer", listOf("down", "up"), setOf("root:inbox", "root:outbox"),
            reached = { app.ferry.ui.tv.explorer.TvExplorerProbe.focused }, backResult = "explorer closed, home",
            open = { c ->
                app.ferry.ui.tv.explorer.TvExplorerProbe.focused = null
                c.t.main { app.ferry.ui.tv.explorer.TvExplorer.reset() }
                c.t.push(Screen.TvExplorer)
                SendHelpers.waitUntil("explorer places", 15_000) { app.ferry.ui.tv.explorer.TvExplorerProbe.focused?.startsWith("root:") == true }
            },
            backDone = { c -> onHome(c) },
        ),
        Row(
            // Ph30 (T21): the book reader (a generated book in the TV's cache); → pages, ← back; Back → home.
            "tv_book", "tv_book", listOf("right", "right", "left"), setOf("paged"),
            reached = { if (app.ferry.ui.reader.tv.TvBookState.fraction > 0f || app.ferry.ui.reader.tv.TvBookState.spine > 0) "paged" else null },
            backResult = "reader closed, home",
            open = { c ->
                openBook(c)
            },
            backDone = { c -> onHome(c) },
        ),
        Row(
            // 2.3 Ph56 (D§8.4): the reading bar; Back closes it, the book stays.
            "tv_book_bar", "tv_book", listOf("left", "right", "right", "right"), setOf("smaller", "larger", "chapters", "goto"),
            reached = { app.ferry.ui.reader.tv.TvBookState.bar?.focus }, backResult = "bar closed, still in the book",
            open = { c -> openBook(c); c.phone.key("ok") },
            backDone = { c -> c.t.screen() is Screen.TvBook && app.ferry.ui.reader.tv.TvBookState.bar?.open == false },
            leave = { c -> leavePlayer(c) },
        ),
        Row(
            // 2.3 Ph56: its chapter list; Back goes to the bar.
            "tv_book_chapters", "tv_book", listOf("down", "down", "up"), setOf("chapter:0", "chapter:1", "chapter:2"),
            reached = { app.ferry.ui.reader.tv.TvBookState.bar?.focus }, backResult = "list closed, the bar is still open",
            open = { c -> openBook(c); c.phone.key("ok"); c.phone.key("right"); c.phone.key("ok") },
            backDone = { app.ferry.ui.reader.tv.TvBookState.bar?.focus == "chapters" },
            leave = { c -> c.phone.key("back"); leavePlayer(c) },
        ),
        Row(
            "install_allow", "install_allow", listOf("down", "up"), setOf("install_allow.open_settings", "install_allow.cancel"),
            reached = { OverlayHost.focusedButton }, backResult = "overlay closed (nothing installed), home",
            open = { c ->
                toRow(c, "apps", "Test.apk")
                c.phone.key("ok")
                SendHelpers.waitUntil("allow installs", 120_000) { c.phone.top() == "install_allow" && InstallFlow.mainFocused }
            },
            backDone = { c -> onHome(c) },
        ),
        Row(
            // Ph32 (M2, CP252): the From phones row (a file a phone copied); OK on a PDF opens the document screen.
            "tv_phones", "tv_home", listOf("ok"), setOf("phones", "tv_doc"),
            reached = { c -> if (c.t.screen() is Screen.TvDoc) "tv_doc" else c.t.current?.row }, backResult = "document closed, home",
            open = { c ->
                val dir = app.ferry.core.cast.ReceivedFiles.dir(Probe.context.filesDir).apply { mkdirs() }
                java.io.File(dir, "From phone.pdf").writeBytes("%PDF-1.4 not a real document".toByteArray())
                c.t.main { app.ferry.ui.tv.TvCopy.kept.value = app.ferry.ui.tv.TvCopy.kept.value + 1 }
                SendHelpers.settle() // the row is read again at once (TvCopy.kept)
                // The focus memory may sit below From phones (Apps, after install_allow): go up first; toRow goes down.
                c.t.waitFocus("a card focused", 20_000) { c.t.current != null }
                var n = 0
                while (c.t.current?.row in setOf("apps", "documents", "other") && n++ < 6) {
                    val r = c.t.current?.row
                    c.phone.key("up")
                    c.t.waitFocus("above $r") { c.t.current?.row != r }
                }
                toRow(c, "phones", "From phone.pdf")
                SendHelpers.settle()
                app.ferry.probe.Shots.take("tv-home-from-phones") // Ph32: vs mockup tv-home (From phones row)
            },
            backDone = { c -> onHome(c) },
            leave = { c ->
                app.ferry.core.cast.ReceivedFiles.dir(Probe.context.filesDir).deleteRecursively()
                c.t.main { app.ferry.ui.tv.TvCopy.kept.value = app.ferry.ui.tv.TvCopy.kept.value + 1 }
            },
        ),
        Row(
            // Ph32 (M2, CP252): the copy overlay at its end ("Saved on this TV"); OK / Back close it.
            "tv_copy", "tv_copy", listOf("down", "up"), setOf("tv_copy.ok"),
            reached = { OverlayHost.focusedButton }, backResult = "overlay closed, home",
            open = { c ->
                c.t.main { app.ferry.ui.tv.TvCopy.info.value = app.ferry.core.model.CopyInfo(9001, "copy", "a.pdf", "ok", 10, 10, from = "Pixel") }
                SendHelpers.waitUntil("copy overlay", 10_000) { c.phone.top() == "tv_copy" && OverlayHost.focusedButton != null }
                app.ferry.probe.Shots.take("tv-copy-overlay")
            },
            backDone = { c -> onHome(c) },
            leave = { c -> c.t.main { app.ferry.ui.tv.TvCopy.resetForTest() } },
        ),
        Row(
            // Ph32 (M2, CP252): the Ferry update overlay ("This isn't a Ferry update — not installed").
            "tv_update", "tv_update", listOf("down", "up"), setOf("tv_update.ok"),
            reached = { OverlayHost.focusedButton }, backResult = "overlay closed, home",
            open = { c ->
                c.t.main { app.ferry.ui.tv.TvCopy.info.value = app.ferry.core.model.CopyInfo(9002, "install", "Ferry.apk", "not_ferry", 10, 10, from = "Pixel") }
                SendHelpers.waitUntil("update overlay", 10_000) { c.phone.top() == "tv_update" && OverlayHost.focusedButton != null }
            },
            backDone = { c -> onHome(c) },
            leave = { c -> c.t.main { app.ferry.ui.tv.TvCopy.resetForTest() } },
        ),
        Row(
            "tv_cast", "tv_cast", listOf("right"), emptySet(),
            reached = { null }, backResult = "cast ended, home",
            open = { c ->
                c.phone.castPhoto()
                SendHelpers.waitUntil("cast", 15_000) { CastSinkImpl.show.value != null }
                Thread.sleep(1_000)
            },
            backDone = { c -> onHome(c) },
        ),
    )

    @Test
    fun everyTvScreenAndOverlayIsReachableWithThePhonesKeys() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        PhoneRemote.detailedLog(true)
        val failures = mutableListOf<String>()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            t.waitOutbox("big.mp4", "photo1.jpg", "Test.apk")
            val big = t.vm.outbox.value!!.files.first { it.name == "big.mp4" }
            val c = Ctx(t, phone, ResumeRule.key(big.name, big.size, big.mtime))
            for (row in rows()) {
                val r = runCatching {
                    SendHelpers.waitUntil("on the TV home before ${row.name}", 15_000) { onHome(c) }
                    row.open(c)
                    val seen = linkedSetOf<String>()
                    row.reached(c)?.let { seen += it }
                    for (k in row.keys) {
                        phone.key(k)
                        row.reached(c)?.let { seen += it }
                    }
                    val logged = SendHelpers.logged("src=phone focus=${row.focus}")
                    val missing = row.expect - seen
                    if (row.name != "tv_home") {
                        phone.key("back")
                        SendHelpers.waitUntil("${row.name}: Back → ${row.backResult}", 10_000) { row.backDone(c) }
                        row.leave(c)
                    }
                    // B256: the next rows start from a card; say so here if the Ups left the list.
                    if (row.name == "tv_home") c.t.waitFocus("tv_home: back on the first row", 5_000) {
                        c.t.current?.row == "pc" && !c.t.vm.bannerFocused
                    }
                    Probe.record("reach_${row.name}", "seen=$seen missing=$missing focus_logged=$logged back='${row.backResult}'")
                    check(missing.isEmpty()) { "${row.name}: never focused $missing (seen $seen)" }
                    check(logged) { "${row.name}: no `key … src=phone focus=${row.focus}` line" }
                }
                r.exceptionOrNull()?.let {
                    failures += "${row.name}: ${it.message}"
                    Probe.record("reach_${row.name}_failed", it)
                    // Back to the home for the next row.
                    phone.stopCast()
                    repeat(3) { if (!onHome(c)) phone.key("back") }
                    if (!onHome(c)) phone.key("home")
                }
            }
        }
        assertTrue("rows failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }
}
