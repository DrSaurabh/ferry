package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.TvOpen
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsLoc
import app.ferry.net.ConnectionState
import app.ferry.player.ResumeRule
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.TvPlayerState
import app.ferry.ui.tv.TvViewerState
import app.ferry.ui.reader.BookProbe
import app.ferry.ui.reader.tv.TvBookState
import app.ferry.ui.reader.tv.TvDocState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph35 (X2, B14, B17): the TV side of the phone's PC tab — the phone's own `open` ([TvOpen]) with `fs/file` addresses
 * of PC-F: a video plays and resumes where the TV's Browse PC left it, a photo in a folder with a non-ASCII name is a
 * slideshow, a PDF and a book open in their readers.
 */
@RunWith(AndroidJUnit4::class)
class TvOpenFromPhoneTest {
    @Test
    fun videoPhotoPdfAndBook() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        AppGraph.prefs.manual = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            SendHelpers.waitUntil("home shown", 20_000) { t.screen() is Screen.TvHome }
            val api = (AppGraph.connection.state.value as ConnectionState.Connected).api

            fun entries(dir: FsLoc): List<FsEntry> = runBlocking { api.fsList(dir).entries }
            fun open(dir: FsLoc, name: String) {
                val l = entries(dir)
                val p = TvOpen.one(l.first { it.name == name }, l, 10_000) { api.absoluteUrl(api.fsFileUrl(dir.child(it.name))) }!!
                assertEquals(CastClient.Answer.Applied, runBlocking { phone.client.controlV2(p.request) })
            }

            // ---- Video: plays; with a saved place (the key the TV's own Browse PC uses) it asks "Resume?".
            val videos = FsLoc("T", listOf("Videos"))
            val clip = entries(videos).first { it.name == "clip.mp4" }
            val key = ResumeRule.key(clip.name, clip.size, clip.mtimeMs)
            AppGraph.resume.remove(key)
            open(videos, "clip.mp4")
            SendHelpers.waitUntil("player", 15_000) { t.screen() is Screen.TvPlayer && TvPlayerState.host != null }
            assertEquals(key, (t.screen() as Screen.TvPlayer).resumeKey)
            SendHelpers.waitUntil("playing", 30_000) { t.main { TvPlayerState.host?.player?.isPlaying == true } }
            // B7 (CO203): what the phone's cast service reads to end its own session.
            assertEquals("pc", runBlocking { phone.client.stateV2() }.source)
            assertEquals("first time: no question", null, TvPlayerState.resumeOffer)
            phone.key("home")
            SendHelpers.waitUntil("home", 10_000) { t.screen() is Screen.TvHome }
            SendHelpers.settle() // the player's own save on leaving is done
            AppGraph.resume.save(key, 45_000, 600_000)
            open(videos, "clip.mp4")
            SendHelpers.waitUntil("resume offered", 15_000) { TvPlayerState.resumeOffer == 45_000L }
            SendHelpers.settle()
            Shots.take("tv-open-resume")
            AppGraph.resume.remove(key)

            // ---- Photo from a folder with a non-ASCII name, over the open player: a slideshow from it.
            val summer = FsLoc("T", listOf("Photos", "Été 海 & 50%"))
            open(summer, "plage #2 é.jpg")
            SendHelpers.waitUntil("slideshow", 15_000) { (t.screen() as? Screen.TvViewer)?.slideshow == true && TvViewerState.name == "plage #2 é.jpg" }
            assertEquals(1, TvViewerState.index)
            SendHelpers.settle()
            Shots.take("tv-open-photo")

            // ---- PDF, then a book (checked against the PC's hash, S2).
            open(FsLoc("T", listOf("Documents")), "report.pdf")
            SendHelpers.waitUntil("PDF", 20_000) { t.screen() is Screen.TvDoc && TvDocState.isOpen }
            open(FsLoc("T", listOf("Books")), "Sample book.epub")
            SendHelpers.waitUntil("book", 60_000) { t.screen() is Screen.TvBook && TvBookState.isOpen && BookProbe.result == "ok" }
            assertTrue("one open replaces the other", t.stackSize() == 2)
            phone.key("home")
            SendHelpers.waitUntil("home again", 10_000) { t.screen() is Screen.TvHome }
        }
    }
}
