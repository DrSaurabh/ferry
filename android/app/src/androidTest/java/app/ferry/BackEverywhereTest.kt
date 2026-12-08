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
 * checks ⋮ on each screen and writes one "Something's wrong" marker from the picker; leaving the picker with picks
 * asks first. Ph14: Preview (long-press) with both Backs. Ph18: Controller/Browse (second test). Needs the PICK_ photos
 * (`push_pick_photos`) and media access (granted by the earlier classes). Checks are on app state (B57).
 * Ph23 (adapted, N1): the 2.1 Home is gone — the app starts on the Send tab, whose root is the picker (no top Back
 * there except inside an album); Discard at the Send root leaves Ferry; the controller is the TV tab's root (its
 * Back → Send). The tab rules themselves: `TabsBackTest`.
 */
@RunWith(AndroidJUnit4::class)
class BackEverywhereTest {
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
            for (s in listOf(Screen.Settings, Screen.Transfer, Screen.FromPc)) {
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

            // ---- The picker (the Send tab's root): album → album list (both Backs), Albums tab in an album → list; picks survive.
            val picker = Screen.Picker(PickerMode.Send)
            PhoneNav.waitScreen(sc, picker)
            PhoneNav.waitOverflow("picker")
            val vm = PhoneNav.picker(sc)
            SendHelpers.clickDesc("PICK_A1.jpg")
            PhoneNav.waitSelection(sc, "PICK_A1.jpg")
            SendHelpers.tap(ctx.getString(R.string.picker_albums))
            SendHelpers.tapUntil("AlbumB", By.text("AlbumB"), UiSelector().text("AlbumB")) { vm.openAlbum.value != null } // B151
            SendHelpers.waitUntil("AlbumB open", 10_000) { vm.openAlbum.value != null }
            SendHelpers.clickDesc("PICK_B1.jpg")
            PhoneNav.waitSelection(sc, "PICK_A1.jpg", "PICK_B1.jpg")

            PhoneNav.tapTopBack { vm.openAlbum.value == null } // album → album list
            SendHelpers.waitUntil("top Back: album list", 10_000) { vm.openAlbum.value == null && vm.albumsTab.value }
            assertEquals(picker, PhoneNav.screen(sc))
            PhoneNav.waitSelection(sc, "PICK_A1.jpg", "PICK_B1.jpg")

            SendHelpers.tapUntil("AlbumA", By.text("AlbumA"), UiSelector().text("AlbumA")) { vm.openAlbum.value != null } // B151
            SendHelpers.waitUntil("AlbumA open", 10_000) { vm.openAlbum.value != null }
            SendHelpers.tap(ctx.getString(R.string.picker_albums)) // Albums tab inside an album → the list
            SendHelpers.waitUntil("Albums tab: album list", 10_000) { vm.openAlbum.value == null && vm.albumsTab.value }

            SendHelpers.tapUntil("AlbumB", By.text("AlbumB"), UiSelector().text("AlbumB")) { vm.openAlbum.value != null } // B151
            SendHelpers.waitUntil("AlbumB open again", 10_000) { vm.openAlbum.value != null }
            d.pressBack() // system Back: album → album list, as the top Back
            SendHelpers.waitUntil("system Back: album list", 10_000) { vm.openAlbum.value == null && vm.albumsTab.value }
            assertEquals(picker, PhoneNav.screen(sc))
            PhoneNav.waitSelection(sc, "PICK_A1.jpg", "PICK_B1.jpg")

            // ---- Ph14 (P12, PO9): Preview (long-press a cell) — top Back and system Back return to the same album,
            // picks intact, and the long-press itself picks nothing.
            SendHelpers.tapUntil("AlbumA", By.text("AlbumA"), UiSelector().text("AlbumA")) { vm.openAlbum.value != null } // B151
            SendHelpers.waitUntil("AlbumA open for the preview", 10_000) { vm.openAlbum.value != null }
            for (how in listOf("top", "system")) {
                SendHelpers.longClickDesc("PICK_A2.jpg")
                SendHelpers.waitUntil("preview open ($how)", 10_000) { PhoneNav.screen(sc) is Screen.Preview }
                SendHelpers.settle()
                PhoneNav.waitOverflow("preview")
                if (how == "top") PhoneNav.tapTopBack { PhoneNav.screen(sc) == picker } else d.pressBack()
                PhoneNav.waitScreen(sc, picker, "$how Back from preview → picker")
                assertTrue("still in the album after the preview", vm.openAlbum.value != null)
                PhoneNav.waitSelection(sc, "PICK_A1.jpg", "PICK_B1.jpg")
                Probe.record("back_ok", "$how preview → picker")
            }
            PhoneNav.tapTopBack { vm.openAlbum.value == null } // album → album list again
            SendHelpers.waitUntil("album list after the preview", 10_000) { vm.openAlbum.value == null && vm.albumsTab.value }

            // ---- ⋮ → Something's wrong in the picker: one marker with the picker's screen name (L4, PO5).
            PhoneNav.tapMore()
            SendHelpers.tap(ctx.getString(R.string.wrong_menu))
            SendHelpers.waitText(ctx.getString(R.string.wrong_title))
            SendHelpers.tap(ctx.getString(R.string.wrong_skip))
            SendHelpers.waitUntil("wrong marker from the picker", 5_000) { SendHelpers.logged(" wrong screen=picker_send") }

            // ---- Leaving with picks asks; Keep picking keeps them; Discard at the Send root leaves Ferry (Ph23).
            d.pressBack()
            SendHelpers.waitText(PhoneNav.discardText(2))
            SendHelpers.tap(ctx.getString(R.string.keep_picking))
            SendHelpers.waitUntil("dialog closed", 5_000) { !d.hasObject(By.text(PhoneNav.discardText(2))) }
            assertEquals(picker, PhoneNav.screen(sc))
            PhoneNav.waitSelection(sc, "PICK_A1.jpg", "PICK_B1.jpg")
            assertFalse("no top Back on the album list at the Send root", d.hasObject(By.text(PhoneNav.topBack)))
            d.pressBack()
            SendHelpers.waitText(PhoneNav.discardText(2))
            SendHelpers.tap(ctx.getString(R.string.discard))
            SendHelpers.waitUntil("back result=discarded_picks", 5_000) { SendHelpers.logged("back screen=picker_send result=discarded_picks") }
            assertTrue("picks discarded", vm.selection.value.isEmpty())
            SendHelpers.waitUntil("Ferry left after Discard at the Send root", 10_000) { sc.state != Lifecycle.State.RESUMED }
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
