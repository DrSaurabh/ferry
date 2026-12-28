package app.ferry

import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.media.PickerMode
import app.ferry.probe.Probe
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.logName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite, Ph13 (B1, U1, L4; design §5.1, H69, CP138): the top Back and the system Back do the same thing on every
 * phone screen. Visits Settings (and Settings › About, Ph19), Transfer and From PC (each left once with the top Back and once with the system
 * Back → the Send tab's root), the picker (album → album list with both Backs, the Albums tab inside an album → list, picks kept),
 * checks ⋮ on each screen and writes one "Feedback" marker from the picker; leaving the picker with picks
 * asks first. Ph14: Preview (long-press) with both Backs. Ph18: Controller/Browse (second test). Needs the PICK_ photos
 * (`push_pick_photos`) and media access (granted by the earlier classes). Checks are on app state (B57).
 * Ph23 (adapted, N1): the 2.1 Home is gone — the app starts on the Send tab, whose root is the picker (no top Back
 * there except inside an album); Discard at the Send root leaves Ferry; the controller is the TV tab's root (its
 * Back → Send). The tab rules themselves: `TabsBackTest`.
 */
@RunWith(AndroidJUnit4::class)
class BackEverywhereTest {
    // B263: the 5 s Undo is lengthened for UiAutomator (it can need longer to see and tap it); reset afterwards.
    @org.junit.Before fun longUndo() { app.ferry.ui.phone.send.UndoTime.ms = 60_000 }
    @org.junit.After fun resetUndo() { app.ferry.ui.phone.send.UndoTime.ms = app.ferry.ui.phone.send.UndoTime.DEFAULT_MS }

    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device

    @Test
    fun backIsTheSameEverywhere() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            PhoneNav.waitOverflow("picker_send")
            assertFalse("the Send root has no Back (Back there leaves Ferry)", d.hasObject(By.text(PhoneNav.topBack)))

            // ---- Settings, Transfer, From PC: top Back and system Back both land on the Send root.
            // Ph27a: a PC folder (PC-A's Ferry outbox) is on the Send tab's stack here, as the other screens.
            // Ph32 (M1): More › Set up another device (its setup server stops with the screen, SetupServerTest).
            for (s in listOf(Screen.Settings, Screen.Transfer, Screen.FromPc, Screen.Received, Screen.PcFolder(app.ferry.core.fs.FsLoc("outbox")), Screen.SetupDevice, Screen.GuideHelp)) {
                for (how in listOf("top", "system")) {
                    sc.onActivity { it.nav!!.push(s) }
                    PhoneNav.waitScreen(sc, s)
                    SendHelpers.settle()
                    PhoneNav.waitOverflow(s.logName)
                    if (how == "top") PhoneNav.tapTopBack { PhoneNav.screen(sc) == PhoneNav.sendRoot } else d.pressBack()
                    PhoneNav.waitScreen(sc, PhoneNav.sendRoot, "$how Back from ${s.logName} → Send")
                    Probe.record("back_ok", "$how ${s.logName} → send")
                }
            }

            // ---- 2.3 Ph52: the overlay of "Delete from this phone…" (Android 11 on): Back is Cancel, the Done screen stays.
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                sc.onActivity { it.nav!!.push(Screen.Transfer) }
                PhoneNav.waitScreen(sc, Screen.Transfer)
                val run = DeleteHelpers.send(sc, DeleteHelpers.prepare(listOf(SendHelpers.findImage("PICK_A3.jpg").let { DeleteHelpers.Photo(it.id, "PICK_A3.jpg", it.uri, 0, 0) })))
                DeleteHelpers.tapDelete()
                DeleteHelpers.waitReady(1)
                d.pressBack()
                SendHelpers.waitUntil("Back closed the delete overlay", 10_000) { DeleteHelpers.flow.active.value == null }
                PhoneNav.waitScreen(sc, Screen.Transfer, "still on the Done screen")
                assertTrue("nothing was deleted", SendHelpers.findImage("PICK_A3.jpg").id > 0)
                d.pressBack()
                PhoneNav.waitScreen(sc, PhoneNav.sendRoot, "Back from the Done screen → Send")
                sc.onActivity { AppGraph.transfers.done(run.id) }
                Probe.record("back_ok", "system delete_confirm → transfer → send")
            }

            // ---- Ph19 [PO9]: Settings › About; top Back and system Back both return to Settings, then Home.
            sc.onActivity { it.nav!!.push(Screen.Settings) }
            PhoneNav.waitScreen(sc, Screen.Settings)
            for (how in listOf("top", "system")) {
                PhoneNav.openAbout(sc)
                SendHelpers.settle()
                PhoneNav.waitOverflow("about")
                if (how == "top") PhoneNav.tapTopBack { PhoneNav.screen(sc) == Screen.Settings } else d.pressBack()
                PhoneNav.waitScreen(sc, Screen.Settings, "$how Back from about → settings")
                Probe.record("back_ok", "$how about → settings")
            }
            d.pressBack()
            PhoneNav.waitScreen(sc, PhoneNav.sendRoot, "Back from settings → Send")

            // ---- 2.3 Ph48: the question about Downloads over the PC tab (updated phones, once): Back closes it, then → Send.
            if (app.ferry.share.DownloadsAccess.canAsk() && !app.ferry.share.DownloadsAccess.full(ctx)) {
                AppGraph.prefs.downloadsStepSeen = false
                PhoneNav.select(sc, app.ferry.ui.nav.Tab.Pc)
                SendHelpers.waitText(ctx.getString(R.string.setup_downloads_title))
                d.pressBack()
                SendHelpers.waitUntil("Back closed the question", 10_000) { AppGraph.prefs.downloadsStepSeen }
                PhoneNav.waitScreen(sc, Screen.PcRoot, "still on the PC tab")
                d.pressBack()
                PhoneNav.waitSend(sc, "Back from the PC tab → Send")
                Probe.record("back_ok", "system downloads_step → pc → send")
            }

            // ---- 2.3 Ph51: the sheet "Look inside" on the tab Devices: Back closes it, the next one → Send.
            AppGraph.prefs.downloadsStepSeen = true
            PhoneNav.select(sc, app.ferry.ui.nav.Tab.Pc)
            val look = java.util.regex.Pattern.compile("(?!All photos).* ▾")
            SendHelpers.tapUntil("<device> ▾", By.text(look), UiSelector().textMatches(look.pattern())) { app.ferry.ui.phone.send.LookProbe.open }
            SendHelpers.waitText(ctx.getString(R.string.look_inside_title))
            d.pressBack()
            SendHelpers.waitUntil("Back closed Look inside", 10_000) { !app.ferry.ui.phone.send.LookProbe.open }
            PhoneNav.waitScreen(sc, Screen.PcRoot, "still on Devices")
            d.pressBack()
            PhoneNav.waitSend(sc, "Back from Devices → Send")
            Probe.record("back_ok", "system look_inside → pc → send")

            // ---- 2.3 Ph57: the reader (a text that is in the cache): ← and the system Back lead to where it was opened.
            val part = AppGraph.docs.newPart().apply { writeText("Ferry reads this.\n") }
            val doc = AppGraph.docs.keep(part, app.ferry.core.reader.DocRef("back.txt", part.length(), key = Probe.sha256(part.readBytes())))
            for (how in listOf("top", "system")) {
                sc.onActivity { it.nav!!.push(Screen.Reader(doc)) }
                SendHelpers.waitUntil("the text is shown", 30_000) { app.ferry.ui.reader.phone.PhoneReaderProbe.ready }
                if (how == "top") {
                    SendHelpers.settle()
                    d.click(d.displayWidth / 2, d.displayHeight / 2) // the middle: title and bar
                    val back = ctx.getString(R.string.back)
                    SendHelpers.tapUntil("reader ←", By.desc(back), UiSelector().description(back)) { app.ferry.ui.reader.phone.PhoneReaderProbe.name == null }
                } else {
                    d.pressBack()
                }
                PhoneNav.waitScreen(sc, PhoneNav.sendRoot, "$how Back from the reader → Send")
                Probe.record("back_ok", "$how reader → send")
            }

            // ---- 2.3 Ph59: music (a silent WAV of this phone).
            val wav = java.io.File(ctx.cacheDir, "back.wav").apply {
                val n = 16_000 * 20
                writeBytes(java.nio.ByteBuffer.allocate(44 + n).order(java.nio.ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + n).put("WAVEfmt ".toByteArray())
                    .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16).put("data".toByteArray()).putInt(n).array())
            }
            for (how in listOf("top", "system")) {
                sc.onActivity { it.nav!!.push(Screen.Music(app.ferry.core.reader.DocRef("back.wav", wav.length(), uri = android.net.Uri.fromFile(wav).toString()))) }
                SendHelpers.waitUntil("the sound is there", 30_000) { app.ferry.ui.phone.preview.MusicProbe.lengthMs > 0 }
                val back = ctx.getString(R.string.back)
                if (how == "top") SendHelpers.tapUntil("music ←", By.desc(back), UiSelector().description(back)) { app.ferry.ui.phone.preview.MusicProbe.name == null } else d.pressBack()
                PhoneNav.waitScreen(sc, PhoneNav.sendRoot, "$how Back from music → Send")
                Probe.record("back_ok", "$how music → send")
            }
            wav.delete()

            // ---- 2.3 Ph58: the guide: ✕ and the system Back lead to where it was opened.
            for (how in listOf("top", "system")) {
                sc.onActivity { it.nav!!.push(Screen.Guide) }
                PhoneNav.waitScreen(sc, Screen.Guide)
                SendHelpers.settle()
                PhoneNav.waitOverflow("guide")
                val close = ctx.getString(R.string.guide_close)
                if (how == "top") SendHelpers.tapUntil("guide ✕", By.desc(close), UiSelector().description(close)) { PhoneNav.screen(sc) == PhoneNav.sendRoot }
                else d.pressBack()
                PhoneNav.waitScreen(sc, PhoneNav.sendRoot, "$how Back from the guide → Send")
                Probe.record("back_ok", "$how guide → send")
            }

            // ---- 2.3 Ph50: the sheet "Send to": Back closes it and changes nothing.
            val chip = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(ctx.getString(R.string.dest_chip, "")) + ".* ▾")
            SendHelpers.tapUntil("To: … ▾", By.text(chip), UiSelector().textMatches(chip.pattern())) { app.ferry.ui.phone.send.SendToProbe.open }
            SendHelpers.waitText(ctx.getString(R.string.send_to_title))
            val before = AppGraph.prefs.chosenId
            d.pressBack()
            SendHelpers.waitUntil("Back closed Send to", 10_000) { !app.ferry.ui.phone.send.SendToProbe.open }
            PhoneNav.waitSend(sc, "still on the Send tab")
            assertEquals("nothing chosen", before, AppGraph.prefs.chosenId)
            Probe.record("back_ok", "system send_to → send")

            // ---- The picker (the Send tab's root). 2.2 (Ph24a, M233; adapted): Back in selection mode clears the
            // picks with Undo, then an album → All photos, then Ferry is left. Albums come from the chip (design §3.1).
            val picker = Screen.Picker(PickerMode.Send)
            PhoneNav.waitScreen(sc, picker)
            PhoneNav.waitOverflow("picker")
            val vm = PhoneNav.picker(sc)
            val all = ctx.getString(R.string.picker_all_photos)
            SendHelpers.pick("PICK_A1.jpg")
            PhoneNav.waitSelection(sc, "PICK_A1.jpg")
            PhoneNav.waitOverflow("picker selection mode") // L4: the selection bar keeps the ⋮
            SendHelpers.tap("$all ▾")
            SendHelpers.tapUntil("AlbumB", By.text("AlbumB"), UiSelector().text("AlbumB")) { vm.album.value != null } // B151
            SendHelpers.pick("PICK_B1.jpg")
            PhoneNav.waitSelection(sc, "PICK_A1.jpg", "PICK_B1.jpg")

            d.pressBack() // selection mode → cleared, Undo offered, still in the album
            SendHelpers.waitUntil("system Back cleared the picks", 10_000) { vm.selection.value.isEmpty() }
            assertTrue("still in AlbumB", vm.album.value != null)
            SendHelpers.tap(ctx.getString(R.string.undo))
            PhoneNav.waitSelection(sc, "PICK_A1.jpg", "PICK_B1.jpg")
            assertEquals(picker, PhoneNav.screen(sc))

            val clear = ctx.getString(R.string.picker_clear)
            SendHelpers.tapUntil("✕", By.desc(clear), UiSelector().description(clear)) { vm.selection.value.isEmpty() } // ✕: no question
            PhoneNav.tapTopBack { vm.album.value == null } // album → All photos
            SendHelpers.waitUntil("top Back: All photos", 10_000) { vm.album.value == null }
            assertEquals(picker, PhoneNav.screen(sc))

            SendHelpers.tap("$all ▾")
            SendHelpers.tapUntil("AlbumA", By.text("AlbumA"), UiSelector().text("AlbumA")) { vm.album.value != null } // B151
            SendHelpers.tap("AlbumA ▾")
            SendHelpers.waitText(all)
            d.pressBack() // the album list closes, the album stays
            SendHelpers.waitUntil("album list closed", 10_000) { !d.hasObject(By.text(all)) }
            assertTrue("still in AlbumA", vm.album.value != null)

            // ---- Preview overlay (tap a cell, U1): the top ← and system Back return to the same album; the tap picks nothing.
            for (how in listOf("top", "system")) {
                SendHelpers.clickDesc("PICK_A2.jpg")
                SendHelpers.waitUntil("preview open ($how)", 10_000) { app.ferry.ui.phone.send.PreviewProbe.open }
                SendHelpers.settle()
                val back = ctx.getString(R.string.back)
                if (how == "top") {
                    SendHelpers.tapUntil("preview ←", By.desc(back), UiSelector().description(back)) { !app.ferry.ui.phone.send.PreviewProbe.open }
                } else {
                    d.pressBack()
                }
                SendHelpers.waitUntil("$how Back from preview → grid", 10_000) { !app.ferry.ui.phone.send.PreviewProbe.open }
                assertEquals(picker, PhoneNav.screen(sc))
                assertTrue("still in the album after the preview", vm.album.value != null)
                assertTrue("the tap picked nothing", vm.selection.value.isEmpty())
                Probe.record("back_ok", "$how preview → grid")
            }
            d.pressBack() // album → All photos (system Back, as the top Back)
            SendHelpers.waitUntil("system Back: All photos", 10_000) { vm.album.value == null }

            // ---- ⋮ → Feedback in the picker: one marker with the picker's screen name (L4, PO5).
            PhoneNav.tapMore()
            SendHelpers.tap(ctx.getString(R.string.wrong_menu))
            SendHelpers.waitText(ctx.getString(R.string.wrong_text)) // RF1: the title is now the same word as the button
            SendHelpers.tap(ctx.getString(R.string.wrong_skip))
            SendHelpers.waitUntil("wrong marker from the picker", 5_000) { SendHelpers.logged(" wrong screen=picker_send") }

            // ---- With a pick: Back clears it (no question), the next Back at the Send root leaves Ferry (Ph23).
            SendHelpers.pick("PICK_A1.jpg")
            PhoneNav.waitSelection(sc, "PICK_A1.jpg")
            d.pressBack()
            SendHelpers.waitUntil("Back cleared the pick", 10_000) { vm.selection.value.isEmpty() }
            assertEquals(Lifecycle.State.RESUMED, sc.state)
            assertFalse("no top Back on All photos at the Send root", d.hasObject(By.text(PhoneNav.topBack)))
            d.pressBack()
            SendHelpers.waitUntil("Ferry left by Back at the Send root", 10_000) { sc.state != Lifecycle.State.RESUMED }
            Probe.record("back_on_send_root", sc.state)
        }
    }

    /**
     * Ph18 [PO9]: the controller (loopback TV, idle → Browse opens at once): system Back closes Browse first and keeps
     * the controller; ⋮ is on the controller. Ph23: the controller is the TV tab's root — no top Back; the system Back
     * goes to the Send tab (twice, the second visit reopens the kept TV tab).
     */
    @Test
    fun controllerAndBrowse() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.lastTv = CastHelpers.loopback
        AppGraph.prefs.lastTvName = "Loopback TV"
        CastHelpers.launchLoopback().use { sc ->
            for (how in listOf("first", "again")) {
                PhoneNav.waitSend(sc)
                PhoneNav.tapTab(sc, app.ferry.ui.nav.Tab.Tv)
                PhoneNav.waitScreen(sc, Screen.Controller)
                SendHelpers.waitText(ctx.getString(R.string.browse_from_phone), 15_000)
                d.pressBack()
                SendHelpers.waitUntil("Browse closed ($how)", 5_000) { !d.hasObject(By.text(ctx.getString(R.string.browse_from_phone))) }
                assertEquals("Back closes Browse first", Screen.Controller, PhoneNav.screen(sc))
                PhoneNav.waitOverflow("controller")
                assertFalse("no top Back on the TV tab's root", d.hasObject(By.text(PhoneNav.topBack)))
                d.pressBack()
                PhoneNav.waitSend(sc, "$how: Back from the controller → Send")
                Probe.record("back_ok", "$how controller → send")
            }
            assertTrue("the phone's Back is never sent to the TV", app.ferry.ui.tv.CastSinkImpl.received.none { it.startsWith("control key") })
        }
    }
}
