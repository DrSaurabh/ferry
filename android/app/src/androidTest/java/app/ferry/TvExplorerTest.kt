package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvPlayerState
import app.ferry.ui.tv.explorer.TvExplorer
import app.ferry.ui.tv.explorer.TvExplorerProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph28a (X4, X2 on the TV, design §4.4): the TV explorer on PC-F (drive T = the generated tree), driven by the
 * phone's `key` actions (as the controller's touch pad sends them; no emulator key loss). Places on the left
 * (links, then the drive), OK on the drive → its folders, D-pad into Videos, OK → clip.mp4 plays (a one-video
 * playlist), Back → the same tile, Back → up one folder (focus on the folder left), Back → the TV home.
 */
@RunWith(AndroidJUnit4::class)
class TvExplorerTest {
    private val pcF get() = Probe.arg("pcF", "10.0.2.2:18771")

    private fun focus(what: String, key: String, timeoutMs: Long = 10_000) {
        SendHelpers.waitUntil("$what (focused ${TvExplorerProbe.focused})", timeoutMs) { TvExplorerProbe.focused == key }
    }

    @Test
    fun browseTheDriveAndPlayAVideo() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        AppGraph.prefs.manual = HostPort.parse(pcF)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            SendHelpers.waitUntil("home shown", 20_000) { t.screen() is Screen.TvHome }
            sc.onActivity { a ->
                TvExplorer.reset()
                a.nav!!.push(Screen.TvExplorer)
            }
            SendHelpers.waitUntil("places listed", 15_000) { TvExplorerProbe.roots != null }
            val roots = TvExplorerProbe.roots!!
            Probe.record("tv_explorer_roots", roots.map { "${it.id}:${it.kind}" })
            val order = roots.filter { !it.isDrive } + roots.filter { it.isDrive }
            assertTrue("drive T listed: $order", order.any { it.id == "T" })
            focus("first place focused", "root:" + order.first().id)
            assertEquals("explorer", app.ferry.ui.tv.TvStates.hub.snapshot().screen)
            SendHelpers.settle()
            Shots.take("tv-explorer-places")

            // Down to the drive, OK: its folders; the focus moves to the first tile.
            repeat(order.indexOfFirst { it.id == "T" }) { phone.key("down") }
            focus("drive focused", "root:T")
            phone.key("ok")
            SendHelpers.waitUntil("drive T listed", 15_000) { TvExplorerProbe.loc == FsLoc("T") && TvExplorerProbe.listing != null }
            val top = TvExplorerProbe.listing!!.entries.map { it.name }
            Probe.record("tv_explorer_t", top)
            assertEquals(listOf("Apps", "Books", "Documents", "Empty folder", "Photos", "Send here", "Videos"), top.take(7))
            assertTrue(top.toString(), top.none { it.startsWith(".") })
            focus("first tile focused", "item:Apps")
            SendHelpers.settle()
            Shots.take("tv-explorer")

            // Grid of 4 (B343): Down → tile 5 (Photos), Right → Send here, Right → Videos; OK opens it.
            phone.key("down")
            focus("second row", "item:Photos")
            phone.key("right")
            focus("Send here tile", "item:Send here")
            phone.key("right")
            focus("Videos tile", "item:Videos")
            phone.key("ok")
            SendHelpers.waitUntil("Videos listed", 15_000) { TvExplorerProbe.loc == FsLoc("T", listOf("Videos")) && TvExplorerProbe.listing != null }
            focus("clip.mp4 focused", "item:clip.mp4")
            phone.key("ok")
            SendHelpers.waitUntil("player", 15_000) { t.screen() is Screen.TvPlayer && TvPlayerState.host != null }
            val s = t.screen() as Screen.TvPlayer
            assertEquals("clip.mp4", s.name)
            assertEquals(listOf("clip.mp4"), s.list.map { it.name })
            SendHelpers.waitUntil("playing", 30_000) { t.main { TvPlayerState.host?.player?.isPlaying == true } }

            // Back: the same folder and tile; Back: up one folder, on the folder left; Back: the TV home.
            phone.key("back")
            SendHelpers.waitUntil("explorer again", 10_000) { t.screen() == Screen.TvExplorer }
            focus("clip.mp4 focused again", "item:clip.mp4")
            phone.key("back")
            SendHelpers.waitUntil("up to T", 10_000) { TvExplorerProbe.loc == FsLoc("T") && TvExplorerProbe.listing != null }
            focus("Videos focused after Back", "item:Videos")
            phone.key("back")
            SendHelpers.waitUntil("TV home", 10_000) { t.screen() is Screen.TvHome && t.stackSize() == 1 }
            assertTrue(SendHelpers.logged("card.ok kind=folder opened=tv_explorer"))
            assertTrue(SendHelpers.logged("card.ok kind=video opened=tv_player"))
        }
    }
}
