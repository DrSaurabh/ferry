package app.ferry

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiSelector
import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.child
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import app.ferry.ui.phone.preview.MusicProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 2.3 Ph59 (D3, design §9): a tap on a sound of PC-F plays it: bar, play, ± 10 s; another app's sound and leaving Ferry pause it,
 * Back ends it. Words under a music name say so, and a list of addresses is never followed.
 */
@RunWith(AndroidJUnit4::class)
class MusicPreviewTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val dir = FsLoc("T", listOf("Documents")).child("Sounds")
    private var idleBefore = 0L

    @Before fun moving() { // the bar moves all the time: never idle
        idleBefore = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 500
    }

    @After fun idleBack() { Configurator.getInstance().waitForIdleTimeout = idleBefore }

    private fun start(test: (ActivityScenario<MainActivity>) -> Unit) {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { PcExplorer.openDeep(it.nav!!, dir) }
            SendHelpers.waitUntil("$dir listed", 20_000) { PcProbe.loc == dir && PhoneNav.screen(sc) == Screen.PcFolder(dir) }
            test(sc)
        }
    }

    private fun open(name: String) = SendHelpers.tapUntil(name, By.text(name), UiSelector().text(name)) { MusicProbe.name == name }
    private fun <T> player(sc: ActivityScenario<MainActivity>, p: ExoPlayer = MusicProbe.player!!, f: (ExoPlayer) -> T): T {
        var out: Result<T>? = null
        sc.onActivity { out = runCatching { f(p) } }
        return out!!.getOrThrow()
    }

    private fun press(text: Int) = ctx.getString(text).let { SendHelpers.clickDesc(it) }
    private fun plays(what: String) = SendHelpers.waitUntil(what, 30_000) {
        check(MusicProbe.message == null) { "message " + ctx.getString(MusicProbe.message!!) }
        MusicProbe.playing
    }

    @Test fun playsAndStops() = start { sc ->
        open("Long tone.m4a")
        plays("it plays")
        SendHelpers.waitUntil("its length is known", 10_000) { MusicProbe.lengthMs in 118_000..122_000 }
        assertTrue("only the sound of a film", player(sc) { p -> p.currentTracks.groups.none { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && it.isSelected } })
        Shots.take("music")

        // ---- pause, ± 10 s, the bar
        press(R.string.remote_pause)
        SendHelpers.waitUntil("paused", 10_000) { !MusicProbe.playing }
        player(sc) { it.seekTo(30_000) }
        press(R.string.remote_fwd10)
        SendHelpers.waitUntil("10 s on", 10_000) { MusicProbe.positionMs in 39_500..40_500 }
        press(R.string.remote_back10)
        SendHelpers.waitUntil("10 s back", 10_000) { MusicProbe.positionMs in 29_500..30_500 }
        SendHelpers.waitUntil("the bar", 10_000) { SendHelpers.hasFresh(By.clazz("android.widget.SeekBar")) }
        val bar = d.findObject(By.clazz("android.widget.SeekBar")).visibleBounds
        d.click(bar.left + bar.width() * 3 / 4, bar.centerY())
        SendHelpers.waitUntil("three quarters: ${MusicProbe.positionMs}", 10_000) { MusicProbe.positionMs in 80_000..100_000 }
        Shots.take("music-paused")
        press(R.string.remote_play)
        plays("it plays on")

        // ---- a call or another app's sound (Android's audio focus): pause, and on again after it
        val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val call = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setOnAudioFocusChangeListener {}.build()
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audio.requestAudioFocus(call))
        SendHelpers.waitUntil("paused for the call", 10_000) { !MusicProbe.playing }
        audio.abandonAudioFocusRequest(call)
        plays("on after the call")

        // ---- Home: silent, and still paused when he comes back
        d.pressHome()
        SendHelpers.waitUntil("silent outside Ferry", 10_000) { !MusicProbe.playing }
        SendHelpers.shell("am start -n app.ferry/.MainActivity")
        SendHelpers.waitText("Long tone.m4a")
        Thread.sleep(1_000)
        assertFalse(MusicProbe.playing)
        press(R.string.remote_play)
        plays("plays again")

        // ---- Back: over, and the folder is there
        val p = MusicProbe.player!!
        d.pressBack()
        SendHelpers.waitUntil("closed", 10_000) { MusicProbe.name == null }
        assertFalse("nothing plays on", player(sc, p) { it.isPlaying })
        assertEquals(Screen.PcFolder(dir), PhoneNav.screen(sc))
        assertTrue(SendHelpers.logged("preview event=open kind=music") && SendHelpers.logged("preview event=close kind=music"))
    }

    @Test fun toTheEndAndAgain() = start { sc ->
        open("Short tone.wav")
        plays("it plays")
        SendHelpers.waitUntil("the end", 20_000) { !MusicProbe.playing && player(sc) { it.playbackState == Player.STATE_ENDED } }
        press(R.string.remote_play)
        plays("from the start again")
        assertTrue("${MusicProbe.positionMs}", MusicProbe.positionMs < 3_500)
        val back = ctx.getString(R.string.back)
        SendHelpers.tapUntil("music ←", By.desc(back), UiSelector().description(back)) { MusicProbe.name == null }
        assertEquals(Screen.PcFolder(dir), PhoneNav.screen(sc))
    }

    @Test fun whatIsNoMusic() {
        val asked = AtomicInteger()
        ServerSocket(18790, 5, InetAddress.getByName("127.0.0.1")).use { srv ->
            thread(isDaemon = true) { runCatching { while (true) srv.accept().use { asked.incrementAndGet() } } }
            start {
                for (name in listOf("Only words.mp3", "List.mp3")) {
                    open(name)
                    SendHelpers.waitUntil("$name: says so", 30_000) { MusicProbe.message == R.string.music_cant_play }
                    SendHelpers.waitText(ctx.getString(R.string.music_cant_play))
                    if (name == "List.mp3") Shots.take("music-cant-play")
                    d.pressBack()
                    SendHelpers.waitUntil("closed", 10_000) { MusicProbe.name == null }
                }
                assertTrue(SendHelpers.logged("preview event=failed kind=music reason="))
                assertEquals("the address in the list wasn't asked", 0, asked.get())
            }
        }
    }
}
