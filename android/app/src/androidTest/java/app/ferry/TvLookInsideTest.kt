package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.fs.FsLoc
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.reader.tv.TvBookState
import app.ferry.ui.reader.tv.TvDocState
import app.ferry.ui.tv.RowFocus
import app.ferry.ui.tv.TvLook
import app.ferry.ui.tv.explorer.TvExplorer
import app.ferry.ui.tv.explorer.TvExplorerProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 Ph54 (B5, D1, design §4.2, §6): the TV looks into PC-P, the CI's phone, from the row **Look inside**: it appears while Home is
 * shown and moves nothing, its note, two photos of one name, a `.csv` as text, Back to the same card; a phone that is gone is not
 * replaced by another device; shortcuts of PC-F are followed or say why not. The host starts PC-P with a note.
 */
@RunWith(AndroidJUnit4::class)
class TvLookInsideTest {
    private val ctx get() = Probe.context
    private val peer = HostPort.parse(Probe.arg("peerP", "10.0.2.2:18775"))!!
    private val peerId = Probe.arg("peerId", "")

    @Before fun ready() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
    }

    @After fun tidy() {
        AppGraph.debugPeers = emptyList()
    }

    private fun focus(what: String, key: String, timeoutMs: Long = 15_000) =
        SendHelpers.waitUntil("$what (focused ${TvExplorerProbe.focused})", timeoutMs) { TvExplorerProbe.focused == key }

    private fun listed(l: FsLoc) = SendHelpers.waitUntil("$l listed", 20_000) { TvExplorerProbe.loc == l && TvExplorerProbe.listing != null }

    @Test fun lookIntoAPhone() {
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            val pc = AppGraph.connection.state.value as ConnectionState.Connected
            t.waitFocus("the PC focused", 20_000) { t.current == RowFocus("pc", 0) }
            assertEquals(pc.name, t.title)
            assertTrue("not there yet", TvLook.shown.none { it.device.address == peer })

            // ---- it appears while Home is shown: last, and the focus stays
            AppGraph.debugPeers = listOf(peer)
            SendHelpers.waitUntil("the phone has a card", 40_000) { TvLook.shown.any { it.device.address == peer } }
            SendHelpers.settle()
            assertEquals("a new card is the last one", peer, TvLook.shown.last().device.address)
            assertEquals(pc.key.key, TvLook.shown.first().device.key.key)
            assertEquals("the focus stays", RowFocus("pc", 0), t.current)
            Shots.take("tv-look-inside")
            repeat(TvLook.shown.size - 1) { phone.key("right") }
            t.waitFocus("the phone's card") { t.title == "Test phone" }
            val card = t.current
            phone.key("ok")
            SendHelpers.waitUntil("its places", 20_000) { t.screen() == Screen.TvExplorer && TvExplorerProbe.roots?.map { it.id } == listOf("photos", "downloads") }
            focus("the first place", "root:photos")
            SendHelpers.waitUntil("its note", 10_000) { TvExplorerProbe.note == ctx.getString(R.string.look_note_own_files) }
            SendHelpers.settle()
            Shots.take("tv-look-phone")

            // ---- photos: All, two of one name, both are there
            phone.key("ok")
            listed(FsLoc("photos"))
            focus("the first album", "item:all")
            phone.key("ok")
            val all = FsLoc("photos", listOf("all"))
            listed(all)
            val entries = TvExplorerProbe.listing!!.entries
            assertEquals(listOf("IMG_0001.jpg", "IMG_0001.jpg", "IMG_0002.jpg", "VID_0003.mp4"), entries.map { it.name }.sorted())
            val first = entries.indexOfFirst { it.name.endsWith(".jpg") }
            focus("the first tile", "item:" + entries[0].id)
            SendHelpers.settle()
            Shots.take("tv-look-album")
            repeat(first) { phone.key("right") }
            focus("a photo", "item:" + entries[first].id)
            phone.key("ok")
            SendHelpers.waitUntil("viewer", 20_000) { t.screen() is Screen.TvViewer }
            val shown = (t.screen() as Screen.TvViewer).photos
            assertEquals("the photos without the video, each once", 3, shown.map { it.url }.toSet().size)
            SendHelpers.settle()
            Shots.take("tv-look-photo")
            phone.key("back")
            SendHelpers.waitUntil("the album again", 15_000) { t.screen() == Screen.TvExplorer && TvExplorerProbe.listing != null }
            focus("the same photo", "item:" + entries[first].id)
            phone.key("back")
            listed(FsLoc("photos"))
            focus("the album that was left", "item:all")

            // ---- Downloads: a .csv is text, whatever kind the other device calls it; the phone itself says that it arrived whole
            sc.onActivity { TvExplorer.focusKey = "item:table.csv"; TvExplorer.loc.value = FsLoc("downloads") }
            listed(FsLoc("downloads"))
            focus("the table", "item:table.csv")
            phone.key("ok")
            SendHelpers.waitUntil("opens as text", 20_000) { (t.screen() as? Screen.TvDoc)?.kind == Screen.TvDoc.TEXT }
            SendHelpers.waitUntil("it is shown (${TvDocState.message})", 30_000) { TvBookState.ready }
            assertTrue(SendHelpers.logged("card.ok kind=text opened=tv_doc"))
            assertTrue("checked by the phone it comes from", SendHelpers.logged("verify dir=down result=ok"))
            SendHelpers.settle()
            Shots.take("tv-look-csv")
            phone.key("back")
            SendHelpers.waitUntil("Downloads again", 15_000) { t.screen() == Screen.TvExplorer && TvExplorerProbe.listing != null }
            focus("the same file", "item:table.csv")
            phone.key("back")

            // ---- Home: the same card; the phone's file isn't in Continue, which opens the PC's
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
            t.waitFocus("the same card") { t.current == card && t.title == "Test phone" }
            assertFalse("not in Continue", AppGraph.books.continueList().any { it.second.name == "table.csv" })
            assertEquals("the TV's own PC is the same", pc.key.key, (AppGraph.connection.state.value as ConnectionState.Connected).key.key)
        }
    }

    /** Rule 0: at the address of the chosen phone another device answers: it is "not there", and nothing of the other is shown. */
    @Test fun aPhoneThatIsGoneIsNotReplacedByAnother() {
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            AppGraph.debugPeers = listOf(peer)
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            t.waitFocus("the PC focused", 20_000) { t.current == RowFocus("pc", 0) }
            val mia = Device(DeviceKey("abcdefabcdefabcd", "Mia's phone"), Device.PHONE, peer.host, peer.port, "2.3.0", listOf("fs"))
            sc.onActivity { a ->
                TvExplorerProbe.roots = null
                TvLook.choose(mia, null)
                a.nav!!.push(Screen.TvExplorer)
            }
            SendHelpers.waitUntil("not there", 40_000) { TvExplorerProbe.gone }
            SendHelpers.waitText(ctx.getString(R.string.look_gone, "Mia's phone"))
            assertNull("nothing of the device that answers there", TvExplorerProbe.roots)
            focus("Look again has the focus", "look_again")
            SendHelpers.settle()
            Shots.take("tv-look-gone")
            phone.key("ok")
            SendHelpers.waitUntil("looked again", 40_000) { SendHelpers.logged("tap id=tv_explorer.look_again") && TvLook.other.value?.gone == true }
            focus("Look again once more", "look_again")
            phone.key("down")
            focus("Back", "back")
            phone.key("ok")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }

            // the real one: found by its own id
            val real = Device(DeviceKey(peerId, "Test phone"), Device.PHONE, peer.host, peer.port, "2.3.0", listOf("fs"))
            sc.onActivity { a ->
                TvLook.choose(real, null)
                a.nav!!.push(Screen.TvExplorer)
            }
            SendHelpers.waitUntil("its places", 30_000) { TvExplorerProbe.roots?.any { it.id == "photos" } == true }
        }
    }

    /** D1, H247: PC-F, `Documents/Links`. */
    @Test fun shortcutsAreFollowedOrSayWhyNot() {
        AppGraph.prefs.manual = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))
        val links = FsLoc("T", listOf("Documents", "Links"))
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            t.waitFocus("the PC focused", 20_000) { t.current == RowFocus("pc", 0) }
            fun at(name: String) {
                sc.onActivity {
                    TvExplorer.focusKey = "item:$name"
                    TvExplorer.loc.value = links.parent()
                }
                listed(links.parent()!!)
                sc.onActivity {
                    TvExplorer.focusKey = "item:$name"
                    TvExplorer.loc.value = links
                }
                listed(links)
                focus(name, "item:$name")
            }
            val conn = AppGraph.connection.state.value as ConnectionState.Connected
            phone.key("ok") // the first card is the PC in use, whatever was looked into before
            SendHelpers.waitUntil("the PC's places", 20_000) { t.screen() == Screen.TvExplorer && TvLook.other.value == null && TvExplorerProbe.roots?.any { it.id == "T" } == true }
            assertEquals("PC-F", conn.api.base, HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771")))

            // ---- to a folder: Back is the folder of the shortcut, on the shortcut
            at("Summer.lnk")
            SendHelpers.waitText("Summer")
            SendHelpers.settle()
            Shots.take("tv-shortcuts")
            phone.key("ok")
            listed(FsLoc("T", listOf("Photos", "2024")))
            phone.key("back")
            listed(links)
            focus("the shortcut again", "item:Summer.lnk")
            assertTrue(SendHelpers.logged("shortcut result=ok"))

            // ---- to a photo and to a document: shown over that folder
            for ((name, want) in listOf<Pair<String, (Screen?) -> Boolean>>("Summer picture.lnk" to { it is Screen.TvViewer && it.photos.size == 1 },
                "Paper.lnk" to { it is Screen.TvDoc && it.kind == Screen.TvDoc.PDF })) {
                at(name)
                phone.key("ok")
                SendHelpers.waitUntil(name, 20_000) { want(t.screen()) }
                SendHelpers.settle()
                phone.key("back")
                SendHelpers.waitUntil("the folder again", 15_000) { t.screen() == Screen.TvExplorer && TvExplorerProbe.loc == links && TvExplorerProbe.listing != null }
                focus("the shortcut again", "item:$name")
            }

            // ---- refused, with the reason, and the focus is back
            for ((name, reason, words) in listOf(
                Triple("Start me.lnk", "program", ctx.getString(R.string.shortcut_program)),
                Triple("Stick.lnk", "no_drive", ctx.getString(R.string.shortcut_no_drive, "E")),
                Triple("Web page.url", "web", ctx.getString(R.string.shortcut_web)))) {
                at(name)
                phone.key("ok")
                SendHelpers.waitUntil("$name refused (${TvExplorerProbe.refused})", 15_000) { TvExplorerProbe.refused == reason && phone.top() == "shortcut" }
                SendHelpers.waitText(words)
                if (reason == "program") {
                    SendHelpers.settle()
                    Shots.take("tv-shortcut-refused")
                }
                phone.key("ok")
                SendHelpers.waitUntil("closed", 10_000) { phone.top() == null && TvExplorerProbe.refused == null }
                focus("the shortcut again", "item:$name")
                assertTrue(SendHelpers.logged("shortcut result=$reason"))
                assertEquals(Screen.TvExplorer, t.screen())
            }
        }
    }
}
