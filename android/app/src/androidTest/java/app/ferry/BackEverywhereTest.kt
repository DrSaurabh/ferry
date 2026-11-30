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
 * Back → Home), the picker (album → album list with both Backs, the Albums tab inside an album → list, picks kept),
 * checks ⋮ on each screen and writes one "Something's wrong" marker from the picker; leaving the picker with picks
 * asks first; Back on Home leaves Ferry. Ph14: Preview (long-press) with both Backs. Ph18: Controller/Browse (second test). Needs the PICK_ photos
 * (`push_pick_photos`) and media access (granted by the earlier classes). Checks are on app state (B57).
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
            PhoneNav.waitScreen(sc, Screen.Home)
            PhoneNav.waitOverflow("home")
            assertFalse("Home has no Back (Back there leaves Ferry)", d.hasObject(By.text(PhoneNav.topBack)))

            // ---- Settings, Transfer, From PC: top Back and system Back both land on Home.
            for (s in listOf(Screen.Settings, Screen.Transfer, Screen.FromPc)) {
                for (how in listOf("top", "system")) {
                    sc.onActivity { it.nav!!.push(s) }
                    PhoneNav.waitScreen(sc, s)
                    SendHelpers.settle()
                    PhoneNav.waitOverflow(s.logName)
                    if (how == "top") PhoneNav.tapTopBack { PhoneNav.screen(sc) == Screen.Home } else d.pressBack()
                    PhoneNav.waitScreen(sc, Screen.Home, "$how Back from ${s.logName} → Home")
                    Probe.record("back_ok", "$how ${s.logName} → home")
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
            PhoneNav.waitScreen(sc, Screen.Home, "Back from settings → Home")

            // ---- The picker: album → album list (both Backs), Albums tab in an album → list; picks survive.
            val picker = Screen.Picker(PickerMode.Send)
            SendHelpers.tap(ctx.getString(R.string.btn_send_photos))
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

            // ---- Leaving with picks asks; Keep picking keeps them; Discard goes Home.
            d.pressBack()
            SendHelpers.waitText(PhoneNav.discardText(2))
            SendHelpers.tap(ctx.getString(R.string.keep_picking))
            SendHelpers.waitUntil("dialog closed", 5_000) { !d.hasObject(By.text(PhoneNav.discardText(2))) }
            assertEquals(picker, PhoneNav.screen(sc))
            PhoneNav.waitSelection(sc, "PICK_A1.jpg", "PICK_B1.jpg")
            PhoneNav.tapTopBack { d.hasObject(By.text(PhoneNav.discardText(2))) }
            SendHelpers.waitText(PhoneNav.discardText(2))
            SendHelpers.tap(ctx.getString(R.string.discard))
            PhoneNav.waitScreen(sc, Screen.Home, "Discard → Home")
            SendHelpers.waitUntil("back result=discarded_picks", 5_000) { SendHelpers.logged("back screen=picker_send result=discarded_picks") }
            assertTrue("picks discarded", vm.selection.value.isEmpty())

            // ---- Back on Home leaves Ferry.
            d.pressBack()
            SendHelpers.waitUntil("Ferry left after Back on Home", 10_000) { sc.state != Lifecycle.State.RESUMED }
            Probe.record("back_on_home", sc.state)
        }
    }

    /**
     * Ph18 [PO9]: the controller (loopback TV, idle → Browse opens at once): system Back closes Browse first and keeps
     * the controller; then the top Back / the system Back land on Home; ⋮ is on the controller.
     */
    @Test
    fun controllerAndBrowse() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.lastTv = CastHelpers.loopback
        AppGraph.prefs.lastTvName = "Loopback TV"
        CastHelpers.launchLoopback().use { sc ->
            for (how in listOf("top", "system")) {
                PhoneNav.waitScreen(sc, Screen.Home)
                val tvBtn = ctx.getString(R.string.btn_tv) // Home's nodes can be stale right after Back (B143/B151)
                SendHelpers.settle()
                SendHelpers.tapUntil("TV", By.text(tvBtn), androidx.test.uiautomator.UiSelector().text(tvBtn)) { PhoneNav.screen(sc) == Screen.Controller }
                PhoneNav.waitScreen(sc, Screen.Controller)
                SendHelpers.waitText(ctx.getString(R.string.browse_from_phone), 15_000)
                d.pressBack()
                SendHelpers.waitUntil("Browse closed ($how)", 5_000) { !d.hasObject(By.text(ctx.getString(R.string.browse_from_phone))) }
                assertEquals("Back closes Browse first", Screen.Controller, PhoneNav.screen(sc))
                PhoneNav.waitOverflow("controller")
                if (how == "top") PhoneNav.tapTopBack { PhoneNav.screen(sc) == Screen.Home } else d.pressBack()
                PhoneNav.waitScreen(sc, Screen.Home, "$how Back from the controller → Home")
                Probe.record("back_ok", "$how controller → home")
            }
            assertTrue("the phone's Back is never sent to the TV", app.ferry.ui.tv.CastSinkImpl.received.none { it.startsWith("control key") })
        }
    }
}
