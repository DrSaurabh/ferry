package app.ferry

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.probe.Probe
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.RowFocus
import app.ferry.ui.tv.TvRemoteBridge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV and API 25 suites (Ph16, M6, CP117) [PS16]: a key injected for the phone (`MainActivity.injectKey`, what the
 * `key` control action does) lands where the remote's key does. For each of up / down / left / right / ok, from a
 * freshly shown Home with the card left of photo1.jpg focused (every direction then has somewhere to go): the remote's key
 * (`UiDevice`, as `TvHelpers.press`) in one launch, the injected key in another; the focused card (or the screen OK
 * opens) must be the same, and must have changed.
 */
@RunWith(AndroidJUnit4::class)
class KeyInjectionTest {
    private data class Landing(val focus: RowFocus?, val screen: Screen?)

    private fun fromPhoto1(press: (TvHelpers, ActivityScenario<MainActivity>) -> Unit): Landing {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            t.waitOutbox("big.mp4", "photo1.jpg", "photo2.jpg")
            t.focusCard("photos", "photo1.jpg")
            // photo1.jpg may be the row's last card (it is on PC-T): one card to the left, so Right has a target too.
            val i = t.current!!.index
            if (i > 0) t.press("left") { it == RowFocus("photos", i - 1) }
            Thread.sleep(800) // a late update banner or outbox refresh settles
            val start = t.current
            press(t, sc)
            SendHelpers.waitUntil("the key moved something (${t.describe()})", 10_000) {
                t.current != start || t.screen() !is Screen.TvHome
            }
            Thread.sleep(600)
            return Landing(if (t.screen() is Screen.TvHome) t.current else null, t.screen())
        }
    }

    @Test
    fun injectedKeysLandWhereTheRemotesKeysDo() {
        // The TV reports its home screen in state v2 (design §1.3).
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            SendHelpers.waitUntil("cast receiver listening", 10_000) { CastReceiverHost.listening }
            val client = CastClient(AppGraph.httpClient(), HostPort("127.0.0.1", CastReceiverHost.PORT))
            SendHelpers.waitUntil("state screen=home", 15_000) { runBlocking { client.stateV2() }.screen == "home" }
            Probe.record("state_home", runBlocking { client.stateV2() })
        }
        for (key in listOf("up", "down", "left", "right", "ok")) {
            val remote = fromPhoto1 { _, _ -> TvHelpers.pressRemote(key) }
            val injected = fromPhoto1 { _, sc ->
                val code = checkNotNull(TvRemoteBridge.keyCode(key))
                sc.onActivity { it.injectKey(code) }
            }
            Probe.record("key_$key", "remote=$remote injected=$injected")
            assertEquals("injected $key lands where the remote's $key does", remote, injected)
        }
        Probe.record("key_src_phone_logged", SendHelpers.logged("src=phone"))
    }
}
