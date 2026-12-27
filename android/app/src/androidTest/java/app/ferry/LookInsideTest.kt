package app.ferry

import android.content.ContentUris
import android.provider.MediaStore
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.core.HostPort
import app.ferry.core.device.Device
import app.ferry.core.download.DownloadStatus
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.child
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.service.Downloads
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.pc.LookViewModel
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import app.ferry.ui.phone.send.LookProbe
import app.ferry.ui.phone.send.PreviewProbe
import app.ferry.ui.phone.send.SendToViewModel
import app.ferry.ui.phone.send.UndoTime
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 Ph51 (B4, H222, design §1.6, §3.4): the tab **Devices** looks into PC-P, the CI's phone: its places, an album with two
 * photos of one name, the notes, Save to phone byte for byte, ticks that don't come along to another device but come back with
 * Undo, the 30-minute rule; the default PC and the Send tab's target stay what they were.
 */
@RunWith(AndroidJUnit4::class)
class LookInsideTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val peer = HostPort.parse(Probe.arg("peerP", "10.0.2.2:18775"))!!
    private val peerId = Probe.arg("peerId", "")
    private val album = FsLoc("photos", listOf("all"))

    @Before fun longUndo() { UndoTime.ms = 60_000 }
    @After fun tidy() {
        UndoTime.ms = UndoTime.DEFAULT_MS
        AppGraph.debugPeers = emptyList()
    }

    private fun look(sc: ActivityScenario<MainActivity>): LookViewModel {
        var v: LookViewModel? = null
        sc.onActivity { v = ViewModelProvider(it)[LookViewModel::class.java] }
        return v!!
    }

    private fun openSheet(chip: String) {
        SendHelpers.tapUntil(chip, By.text(chip), UiSelector().text(chip)) { LookProbe.open }
        SendHelpers.waitUntil("the devices are listed", 40_000) { LookProbe.rows.any { it.address == peer } }
        SendHelpers.settle()
    }

    private fun pick(at: HostPort) {
        val name = LookProbe.names[LookProbe.rows.indexOfFirst { it.address == at }]
        SendHelpers.tapUntil(name, By.text(name), UiSelector().text(name)) { !LookProbe.open }
    }

    private fun open(sc: ActivityScenario<MainActivity>, text: String, want: FsLoc) {
        SendHelpers.tapUntil(text, By.text(text), UiSelector().text(text)) { (PhoneNav.screen(sc) as? Screen.PcFolder)?.let { it.loc == want && it.device?.id == peerId } == true }
        SendHelpers.waitUntil("listing of $want", 15_000) { PcProbe.loc == want }
    }

    @Test fun lookIntoAPhone() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.downloadsStepSeen = true
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            val pc = (AppGraph.connection.state.value as app.ferry.net.ConnectionState.Connected)
            AppGraph.debugPeers = listOf(peer)
            PhoneNav.tapTab(sc, Tab.Pc)
            SendHelpers.waitText(ctx.getString(R.string.pc_quick_links), 15_000)

            // ---- the sheet: the PC first and ticked; the phone is one tap away
            openSheet(pc.name + " ▾")
            Shots.take("look-inside")
            assertEquals(0, LookProbe.ticked)
            assertEquals(Device.PC, LookProbe.rows[0].type)
            pick(peer)
            val vm = look(sc)
            SendHelpers.waitUntil("the phone is there", 20_000) { vm.other.value?.api != null }
            SendHelpers.waitText("Photos and videos")
            SendHelpers.waitText("Test phone ▾")
            assertFalse("nothing of the PC is left", SendHelpers.hasFresh(By.text(ctx.getString(R.string.pc_quick_links))))
            SendHelpers.waitText(ctx.getString(R.string.look_note_own_files)) // the host started PC-P with this note
            SendHelpers.settle()
            Shots.take("device-places")

            // ---- an album: two photos have one name, both are there
            open(sc, "Photos and videos", FsLoc("photos"))
            open(sc, "All", album)
            val entries = PcProbe.listing!!.entries
            assertEquals(listOf("IMG_0001.jpg", "IMG_0001.jpg", "IMG_0002.jpg", "VID_0003.mp4"), entries.map { it.name }.sorted())
            assertFalse("no search there", SendHelpers.hasFresh(By.desc(ctx.getString(R.string.pc_search))))
            SendHelpers.settle()
            Shots.take("device-album")

            // ---- one of the two is saved, exactly the one that was meant
            val api = vm.other.value!!.api!!
            val key = vm.other.value!!.device.key
            val twin = entries.last { it.name == "IMG_0001.jpg" }
            val at = album.child(twin)
            val want = Probe.http.newCall(Request.Builder().url(api.absoluteUrl(api.fsFileUrl(at))).build()).execute().use { it.body!!.bytes() }
            val id = Downloads.fsId(key, at)
            sc.onActivity { PcExplorer.save(it, api, key, listOf(at to twin)) }
            SendHelpers.waitUntil("saved", 60_000) { AppGraph.downloads.state.value[id] is DownloadStatus.Done }
            val saved = android.net.Uri.parse((AppGraph.downloads.state.value[id] as DownloadStatus.Done).openUri)
            assertArrayEquals(want, ctx.contentResolver.openInputStream(saved)!!.use { it.readBytes() })
            assertTrue(ContentUris.parseId(saved) > 0)
            ctx.contentResolver.delete(saved, null, null)

            // ---- the preview pages through it
            SendHelpers.clickDesc("IMG_0002.jpg")
            SendHelpers.waitUntil("preview", 10_000) { PreviewProbe.open }
            d.pressBack()
            SendHelpers.waitUntil("closed", 10_000) { !PreviewProbe.open }

            // ---- ticks don't come along to another device; Undo brings them back
            SendHelpers.waitUntil("a tick", 30_000) {
                SendHelpers.clearNodeCache()
                val o = d.findObject(By.desc("IMG_0002.jpg"))
                runCatching { o?.visibleBounds?.let { b -> d.swipe(b.centerX(), b.centerY(), b.centerX(), b.centerY(), 200) } }
                SendHelpers.settle()
                PcProbe.selected.size == 1
            }
            val ticked = PcProbe.selected
            openSheet("Test phone ▾")
            pick(pc.api.base)
            PhoneNav.waitScreen(sc, Screen.PcRoot)
            assertNull(vm.other.value)
            SendHelpers.waitText(ctx.getString(R.string.pc_quick_links), 15_000)
            val undo = ctx.getString(R.string.undo)
            SendHelpers.waitText(ctx.resources.getQuantityString(R.plurals.picks_cleared, 1, 1))
            SendHelpers.tapUntil(undo, By.text(undo), UiSelector().text(undo)) { (PhoneNav.screen(sc) as? Screen.PcFolder)?.loc == album }
            SendHelpers.waitUntil("ticked again", 20_000) { PcProbe.loc == album && PcProbe.selected == ticked && vm.other.value?.api != null }
            d.pressBack() // the ticks
            SendHelpers.waitUntil("ticks cleared", 10_000) { PcProbe.selected.isEmpty() }

            // ---- up to the places, then to Send
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.PcFolder(FsLoc("photos"), key))
            open(sc, "All", album)

            // ---- away for more than 30 minutes: the PC again, and its places
            sc.onActivity { vm.left(0); vm.back(30 * 60_000L, false) }
            assertNotNull("not yet", vm.other.value)
            sc.onActivity { vm.left(0); vm.back(31 * 60_000L, true) }
            assertNotNull("never while something is ticked", vm.other.value)
            sc.onActivity { vm.left(0); vm.back(31 * 60_000L, false) }
            PhoneNav.waitScreen(sc, Screen.PcRoot, "the folder of the phone is closed")
            SendHelpers.waitText(ctx.getString(R.string.pc_quick_links), 15_000)

            assertEquals("the default PC is the same", pc.key.id, AppGraph.prefs.chosenId ?: pc.key.id)
            var target: Device? = null
            sc.onActivity { target = ViewModelProvider(it)[SendToViewModel::class.java].device.value }
            assertNull("the Send tab has its own", target)
        }
    }

    /** Rule 0: at the address of the chosen phone another device answers: it is "not there", and nothing of the other is shown. */
    @Test fun aPhoneThatIsGoneIsNotReplacedByAnother() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.downloadsStepSeen = true
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            AppGraph.debugPeers = listOf(peer)
            PhoneNav.select(sc, Tab.Pc)
            val vm = look(sc)
            val mia = Device(app.ferry.core.device.DeviceKey("abcdefabcdefabcd", "Mia's phone"), Device.PHONE, peer.host, peer.port, "2.3.0", listOf("fs"))
            sc.onActivity { vm.choose(mia) }
            SendHelpers.waitUntil("not there", 30_000) { vm.other.value?.gone == true }
            SendHelpers.waitText(ctx.getString(R.string.look_gone, "Mia's phone"))
            assertFalse("nothing of the device that answers there", SendHelpers.hasFresh(By.text("Photos and videos")))
            assertTrue(SendHelpers.logged("device event=gone id=abcd type=phone in_use=yes"))
            SendHelpers.settle()
            Shots.take("device-gone")
            val other = ctx.getString(R.string.look_other)
            SendHelpers.tapUntil(other, By.text(other), UiSelector().text(other)) { LookProbe.open }
            SendHelpers.waitUntil("the devices are listed", 40_000) { LookProbe.rows.any { it.address == peer } }
            SendHelpers.settle()
            pick(peer)
            SendHelpers.waitUntil("that one is there", 20_000) { vm.other.value?.api != null }
            SendHelpers.waitText("Photos and videos")
        }
    }
}
