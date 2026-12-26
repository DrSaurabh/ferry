package app.ferry

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.cast.CastPhase
import app.ferry.cast.CastProblem
import app.ferry.cast.CastSession
import app.ferry.core.HostPort
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CastState
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.TabNavigator
import app.ferry.ui.phone.CastViewModel
import app.ferry.ui.phone.TvChoice
import org.junit.Assert.assertTrue
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite class 10 (plan §4.14), Ph10: screenshots of the screens and states the other classes don't reach, for
 * the wording review. Home: PC not found / not on Wi-Fi / older Ferry on the PC (shown with
 * `ConnectionManager.showForTest`) and the interrupted-transfer card; Settings with "Still stopping?" open; Play on TV
 * with no TV (real: broadcasts don't reach the host from the emulator) and with several TVs (list set in the
 * ViewModel); the controller while a cast starts and after each way a cast can end (`Casting.showForTest`, no cast running).
 * The real screens with real data (picker, transfer, summary, From PC, the controller playing/paused, notifications) are shot
 * by the classes that test them. Every check is on app state; the text on screen is only photographed (B57, B82).
 */
@RunWith(AndroidJUnit4::class)
class PhoneScreenshotTour {
    private val ctx get() = Probe.context

    private fun screen(sc: ActivityScenario<MainActivity>): Screen? {
        var s: Screen? = null
        sc.onActivity { s = it.nav?.current }
        return s
    }

    /** Ph23 (N1): [s] on its own tab (Settings on More, the controller on TV, From PC on PC, the picker on Send). */
    private fun go(sc: ActivityScenario<MainActivity>, s: Screen) {
        sc.onActivity { a ->
            val tabs = a.tabs!!
            tabs.select(TabNavigator.tabOf(s), from = "test")
            val n = tabs.nav
            while (n.stack.size > 1) n.pop()
            if (n.current != s) n.push(s)
        }
        SendHelpers.waitUntil("screen $s", 10_000) { screen(sc) == s }
    }

    private fun shot(name: String) {
        SendHelpers.settle()
        Shots.take("tour-$name")
    }

    @Test
    fun tour() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.lastTv = null // Play on TV must not find a remembered TV here
        AppGraph.casting.showForTest(null)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            SendHelpers.waitUntil("Send tab", 10_000) { screen(sc) == PhoneNav.sendRoot }
            shot("send") // the Send tab (Ph34: named after the tabs, not 2.1's Home)
            go(sc, Screen.More)
            shot("more")
            go(sc, Screen.PcRoot) // Ph27a: the explorer's root (quick links, drives) on PC-A
            shot("pc-tab")
            go(sc, Screen.FromPc) // the 2.1 list, still offered for a 2.1 PC (B282)
            shot("pc-old-outbox")
            go(sc, Screen.PcRoot)

            // ---- The PC tab (2.1 Home's status card, Ph23): the "not connected" states, M232's other network.
            val conn = AppGraph.connection
            val states = listOf(
                "pc-not-found" to ConnectionState.NotFound(emptyList()),
                "pc-no-wifi" to ConnectionState.NoWifi,
                "pc-old" to ConnectionState.OldPc(HostPort.parse(Probe.pc)!!),
                "pc-not-home" to ConnectionState.NotHome(HostPort.parse(Probe.pc)!!, "Family-PC"),
                "pc-looking" to ConnectionState.Looking,
            )
            for ((name, s) in states) {
                Probe.instrumentation.runOnMainSync { conn.showForTest(s) }
                SendHelpers.waitUntil(name, 5_000) { conn.state.value == s }
                shot(name)
            }
            conn.refresh()
            SendHelpers.waitConnected()

            // ---- The Send tab after vivo stopped a transfer (interrupted card with the vivo steps) [A8].
            go(sc, PhoneNav.sendRoot)
            AppGraph.interrupted.value = 3
            shot("send-interrupted")
            AppGraph.interrupted.value = 0

            // ---- Settings with "Still stopping?" open.
            go(sc, Screen.Settings)
            SendHelpers.tap(ctx.getString(R.string.settings_still_stopping))
            shot("settings-still-stopping")

            // ---- Ph11b (L2, H76): Settings' logging section — "Trial logging" (on by default) and the name field.
            val trial = ctx.getString(R.string.settings_trial_logging)
            for (i in 1..5) {
                if (SendHelpers.device.hasObject(By.text(trial))) break
                val w = SendHelpers.device.displayWidth
                val h = SendHelpers.device.displayHeight
                SendHelpers.device.swipe(w / 2, h * 3 / 4, w / 2, h / 4, 20)
                Thread.sleep(400)
            }
            SendHelpers.waitText(trial)
            assertTrue("Trial logging is on by default (H55)", AppGraph.prefs.logDetailed)
            shot("settings-logging")
            // 2.3 Ph47: what others can see while Ferry is open, said in one line.
            PhoneNav.scrollToText(ctx.getString(R.string.share_note))
            shot("settings-share")

            // ---- Ph11b (L4): the Send tab's ⋮ → "Feedback" → the dialog; Skip writes the marker.
            go(sc, PhoneNav.sendRoot)
            // Ph13: Settings has a ⋮ too now, so the find can catch it while Send replaces it (stale) → tapUntil.
            SendHelpers.settle()
            SendHelpers.tapUntil("⋮", By.desc("More"), androidx.test.uiautomator.UiSelector().description("More")) { SendHelpers.device.hasObject(By.text(ctx.getString(R.string.wrong_menu))) }
            SendHelpers.tap(ctx.getString(R.string.wrong_menu))
            SendHelpers.waitText(ctx.getString(R.string.wrong_text)) // RF1: the title is now the same word as the button
            shot("wrong-dialog")
            SendHelpers.tap(ctx.getString(R.string.wrong_skip))
            SendHelpers.waitUntil("wrong marker logged", 5_000) { AppGraph.events.snapshot().any { it.contains(" wrong screen=picker_send") } }

            // ---- The controller (Ph18, M21/M25-C3; Ph23: the TV tab): no TV answers (real), then several TVs.
            var vm: CastViewModel? = null
            sc.onActivity { vm = ViewModelProvider(it)[CastViewModel::class.java] }
            val cast = checkNotNull(vm)
            go(sc, Screen.Controller)
            SendHelpers.waitUntil("find finished", 30_000) { cast.findsDone > 0 && !cast.finding.value }
            Probe.record("tour_tvs_found", cast.found.value)
            assertTrue("no TV on the emulator's network", cast.found.value.isEmpty() && cast.chosen.value == null)
            shot("controller-no-tv")
            Probe.instrumentation.runOnMainSync {
                cast.found.value = listOf(
                    TvChoice(HostPort("192.168.1.20", 8766), "Living room Fire TV"),
                    TvChoice(HostPort("192.168.1.21", 8766), "Bedroom Fire TV"),
                )
                cast.chosen.value = null
            }
            shot("controller-several-tvs")
            Probe.instrumentation.runOnMainSync { cast.found.value = emptyList() }

            // ---- The controller with a phone cast: starting, then every way a cast ends.
            val tv = HostPort("192.168.1.20", 8766)
            val video = CastState(kind = "video", count = 1, title = "VID_20250101_120000.mp4", playing = true,
                positionMs = 83_000, durationMs = 245_000)
            val starting = CastSession(901, tv, "Living room Fire TV", CastRequest.VIDEO, 1, CastPhase.Starting)
            Probe.instrumentation.runOnMainSync { AppGraph.casting.showForTest(starting) }
            go(sc, Screen.Controller)
            shot("controller-starting")
            val endings = listOf<Pair<String, CastProblem?>>(
                "controller-ended-stop" to null,
                "controller-ended-cant-serve" to CastProblem.CantServe,
                "controller-ended-cant-reach-tv" to CastProblem.CantReachTv,
                "controller-ended-tv-refused" to CastProblem.TvRefused,
                "controller-ended-lost-tv" to CastProblem.LostTv,
            )
            for ((name, problem) in endings) {
                val ended = starting.copy(phase = CastPhase.Ended, tvState = video, problem = problem)
                Probe.instrumentation.runOnMainSync { AppGraph.casting.showForTest(ended) }
                SendHelpers.waitUntil(name, 5_000) { AppGraph.casting.session.value == ended }
                shot(name)
            }
            Probe.instrumentation.runOnMainSync { AppGraph.casting.showForTest(null) }
            go(sc, PhoneNav.sendRoot)
        }
    }
}
