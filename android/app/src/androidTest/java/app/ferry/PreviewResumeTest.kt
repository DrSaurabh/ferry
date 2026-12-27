package app.ferry

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Configurator
import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import app.ferry.player.ResumeRule
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import app.ferry.ui.phone.send.PreviewProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 RF2 (A2, H220): a PC video (PC-F, `Photos/Films`, two videos of 2 minutes) opened again on the phone continues by
 * itself where it stopped, with "Continued from 0:45" and **Start over** for 8 s; the screen stays on while it plays;
 * swiping to the next video and back keeps the two places apart; the end forgets the place.
 */
@RunWith(AndroidJUnit4::class)
class PreviewResumeTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val films = FsLoc("T", listOf("Photos", "Films"))
    private val idleBefore = Configurator.getInstance().waitForIdleTimeout

    /** A playing video never leaves the UI idle for long; the line under test lives 8 s. */
    @Before fun shortIdle() { Configurator.getInstance().waitForIdleTimeout = 500 }
    @After fun idleBack() { Configurator.getInstance().waitForIdleTimeout = idleBefore }

    private fun <T> player(sc: ActivityScenario<MainActivity>, f: (ExoPlayer) -> T): T {
        var out: Result<T>? = null
        sc.onActivity { out = runCatching { f(checkNotNull(PreviewProbe.player) { "no player" }) } }
        return out!!.getOrThrow()
    }

    private fun key(name: String): String = PcProbe.listing!!.entries.first { it.name == name }.let { ResumeRule.key(it.name, it.size, it.mtimeMs) }

    private fun pos(sc: ActivityScenario<MainActivity>) = player(sc) { it.currentPosition }

    private fun watchFrom(sc: ActivityScenario<MainActivity>, ms: Long) {
        player(sc) { it.seekTo(ms) }
        SendHelpers.waitUntil("playing at $ms", 30_000) { player(sc) { it.isPlaying && it.currentPosition > ms } }
    }

    private fun swipeTo(page: Int) {
        val y = d.displayHeight / 2
        val (from, to) = (d.displayWidth * 4 / 5 to d.displayWidth / 5).let { if (page == 1) it else it.second to it.first }
        repeat(3) { i ->
            d.swipe(from, y, to, y, 20)
            val end = System.currentTimeMillis() + 4_000
            while (System.currentTimeMillis() < end) {
                if (PreviewProbe.page == page) return
                Thread.sleep(100)
            }
            Probe.record("swipe_retry", "page $page #${i + 1}")
        }
        throw AssertionError("no swipe to page $page")
    }

    private fun near(what: String, want: Long, got: Long, late: Long) =
        assertTrue("$what: $got ms, expected about $want ms", got in (want - 500)..(want + late))

    @Test
    fun continuesWhereItStoppedAndStartOver() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { PcExplorer.openDeep(it.nav!!, films) }
            PhoneNav.waitScreen(sc, Screen.PcFolder(films))
            SendHelpers.waitUntil("Films listed", 15_000) { PcProbe.loc == films && PcProbe.listing?.entries?.size == 2 }
            val one = key("Film one.mp4")
            val two = key("Film two.mp4")

            // ---- First time: from the start, no line.
            SendHelpers.clickDesc("Film one.mp4")
            SendHelpers.waitUntil("first video plays", 30_000) { PreviewProbe.open && PreviewProbe.videoPlaying }
            assertEquals(null, PreviewProbe.continuedMs)
            assertTrue("from the start", pos(sc) < 25_000)
            // RO9: Android's own list of what keeps the screen on.
            SendHelpers.waitUntil("the screen is kept on", 10_000) { PreviewProbe.keepsScreenOn && SendHelpers.shell("dumpsys power").contains("SCREEN_BRIGHT_WAKE_LOCK") }

            // ---- A pause saves at once; the screen may go off again.
            watchFrom(sc, 45_000)
            player(sc) { it.pause() }
            val paused = pos(sc)
            SendHelpers.waitUntil("saved at the pause", 5_000) { AppGraph.resume.get(one) != null }
            near("saved at the pause", paused, AppGraph.resume.get(one)!!.posMs, 500)
            SendHelpers.waitUntil("paused: the screen isn't kept on", 5_000) { !PreviewProbe.keepsScreenOn }
            player(sc) { it.play() }
            SendHelpers.waitUntil("plays on", 10_000) { PreviewProbe.videoPlaying }

            // ---- Back, open again: it continues there, and says so.
            d.pressBack()
            SendHelpers.waitUntil("closed", 10_000) { !PreviewProbe.open }
            val left = AppGraph.resume.get(one)!!.posMs
            Probe.record("left_at", "$left ms (paused $paused)")
            assertTrue("saved on closing: $left", left >= paused)
            SendHelpers.clickDesc("Film one.mp4")
            SendHelpers.waitUntil("continued", 30_000) { PreviewProbe.continuedMs != null }
            assertEquals(left, PreviewProbe.continuedMs)
            near("continues there", left, pos(sc), 5_000)
            SendHelpers.waitText(ctx.getString(R.string.preview_continued, ResumeRule.clock(left)), 6_000)
            Shots.take("pc-preview-continued")
            assertTrue("logged", SendHelpers.logged("play event=resumed pos=$left"))
            SendHelpers.waitUntil("the line goes away by itself", 15_000) { PreviewProbe.continuedMs == null }
            assertTrue("and the video plays on", PreviewProbe.videoPlaying)

            // ---- The next video has its own place.
            swipeTo(1)
            SendHelpers.waitUntil("second video plays", 30_000) { PreviewProbe.videoPlaying && pos(sc) < 25_000 }
            assertEquals("never seen: no line", null, PreviewProbe.continuedMs)
            val oneLeft = AppGraph.resume.get(one)!!.posMs
            assertTrue("the first one's place moved on: $oneLeft", oneLeft > left)
            watchFrom(sc, 75_000)
            swipeTo(0)
            SendHelpers.waitUntil("first one continued", 30_000) { PreviewProbe.continuedMs != null }
            assertEquals(oneLeft, PreviewProbe.continuedMs)
            val twoLeft = AppGraph.resume.get(two)!!.posMs
            near("the second one's place", 75_000, twoLeft, 15_000)
            swipeTo(1)
            SendHelpers.waitUntil("second one continued", 30_000) { PreviewProbe.continuedMs == twoLeft }

            // ---- Start over: from 0, the line is gone, the old place too.
            SendHelpers.tap(ctx.getString(R.string.start_over), 6_000)
            SendHelpers.waitUntil("from the start", 10_000) { PreviewProbe.continuedMs == null && pos(sc) < 8_000 && PreviewProbe.videoPlaying }
            assertEquals(null, AppGraph.resume.get(two))
            d.pressBack()
            SendHelpers.waitUntil("closed again", 10_000) { !PreviewProbe.open }
            assertEquals("a short look is not kept", null, AppGraph.resume.get(two))
            assertNotNull("the first one's place is kept", AppGraph.resume.get(one))

            // ---- Watched to the end: next time from the start.
            SendHelpers.clickDesc("Film one.mp4")
            SendHelpers.waitUntil("first one again", 30_000) { PreviewProbe.continuedMs != null }
            player(sc) { it.seekTo(it.duration - 2_000) }
            SendHelpers.waitUntil("ended", 30_000) { player(sc) { it.playbackState == Player.STATE_ENDED } }
            SendHelpers.waitUntil("place forgotten", 5_000) { AppGraph.resume.get(one) == null }
            d.pressBack()
            SendHelpers.waitUntil("closed at the end", 10_000) { !PreviewProbe.open }
            assertEquals(null, AppGraph.resume.get(one))
        }
    }

    /** Ph51 (A2): a video of another phone (PC-P) in the tab Devices goes on where it stopped, too. */
    @Test
    fun aVideoOfAnotherPhoneContinues() {
        val peer = HostPort.parse(Probe.arg("peerP", "10.0.2.2:18775"))!!
        val album = FsLoc("photos", listOf("all"))
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        try {
            LaunchHelpers.launch().use { sc ->
                SendHelpers.waitConnected()
                PhoneNav.waitSend(sc)
                AppGraph.debugPeers = listOf(peer)
                PhoneNav.select(sc, Tab.Pc)
                kotlinx.coroutines.runBlocking { AppGraph.devices.refresh() }
                val phone = AppGraph.devices.list.value.single { it.address == peer }
                sc.onActivity { a ->
                    androidx.lifecycle.ViewModelProvider(a)[app.ferry.ui.phone.pc.LookViewModel::class.java].choose(phone)
                    PcExplorer.openDeep(a.nav!!, album, phone.key)
                }
                SendHelpers.waitUntil("album listed", 20_000) { PcProbe.loc == album && PcProbe.listing?.entries?.any { it.name == "VID_0003.mp4" } == true }
                val film = key("VID_0003.mp4")
                SendHelpers.clickDesc("VID_0003.mp4")
                SendHelpers.waitUntil("plays", 30_000) { PreviewProbe.open && PreviewProbe.videoPlaying }
                watchFrom(sc, 45_000)
                d.pressBack()
                SendHelpers.waitUntil("closed", 10_000) { !PreviewProbe.open }
                val left = AppGraph.resume.get(film)!!.posMs
                SendHelpers.clickDesc("VID_0003.mp4")
                SendHelpers.waitUntil("continued", 30_000) { PreviewProbe.continuedMs == left }
                near("continues there", left, pos(sc), 5_000)
                d.pressBack()
                SendHelpers.waitUntil("closed again", 10_000) { !PreviewProbe.open }
            }
        } finally {
            AppGraph.debugPeers = emptyList()
        }
    }
}
