package app.ferry

import android.content.Intent
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import app.ferry.core.HostPort
import app.ferry.probe.Probe
import app.ferry.probe.Shots

/** Shared setup of the Ph4 launch tests (plan §4.14): clean Prefs, PC address from `-e pcA`, debug extras. */
object LaunchHelpers {
    fun cleanPrefs(welcomeDone: Boolean) {
        AppGraph.prefs.clear()
        AppGraph.prefs.manual = HostPort.parse(Probe.pc)
        AppGraph.prefs.welcomeDone = welcomeDone
        AppGraph.prefs.downloadsStepSeen = true // 2.3 Ph48: the question of an updated phone has its own test (DownloadsAccessTest)
        AppGraph.resume.clear() // TV video positions (Ph8b)
        AppGraph.books.clear() // TV book positions (Ph30)
        // Ph13: the stop card reads the in-memory copy, loaded at process start before this clear (a class that was
        // force-stopped mid-send leaves a count; the taller 2.1 card pushed Home's last button off screen).
        AppGraph.interrupted.value = 0
        // Ph15 (B161): a class force-stopped mid-send leaves a send queue, which the next send would merge in.
        AppGraph.sendQueues.deleteAll("test start")
    }

    /** MainActivity with the debug extras the suite asks for (`-e app.ferry.debug.NET any` on API 25 [PR2]). */
    fun launch(open: String? = null): ActivityScenario<MainActivity> {
        val i = Intent(Probe.context, MainActivity::class.java)
        if (open != null) i.putExtra(MainActivity.EXTRA_OPEN, open)
        Probe.arg(DeviceMode.EXTRA_NET, "").takeIf { it.isNotEmpty() }?.let { i.putExtra(DeviceMode.EXTRA_NET, it) }
        // `-e app.ferry.debug.UI tv`: the TV layout on a phone image (API 25 suite, audit O6).
        Probe.arg(DeviceMode.EXTRA_UI, "").takeIf { it.isNotEmpty() }?.let { i.putExtra(DeviceMode.EXTRA_UI, it) }
        return ActivityScenario.launch(i)
    }

    fun waitForText(rule: ComposeTestRule, text: String, timeoutMs: Long = 30_000) =
        waitFor("text '$text'", rule, timeoutMs) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    /**
     * waitUntil that leaves evidence when it times out (artifacts can't be downloaded here, B27): a screenshot,
     * the connection state and the app's RingLog go into the probe results / job log.
     */
    fun waitFor(what: String, rule: ComposeTestRule, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        try {
            rule.waitUntil(timeoutMs, condition)
        } catch (e: Throwable) {
            Probe.record("wait_failed", "$what; state=${AppGraph.connection.state.value} network=${AppGraph.network.chosen.value}")
            for (line in AppGraph.ringLog.snapshot().takeLast(40)) Probe.record("ringlog", line)
            runCatching { Shots.take("fail-" + what.filter { it.isLetterOrDigit() }.take(30)) }
            throw e
        }
    }

    /** Lets the last frame reach the screen before a screenshot. */
    fun settle(rule: ComposeTestRule) {
        rule.waitForIdle()
        Thread.sleep(700)
    }

    fun hasTag(rule: ComposeTestRule, tag: String): Boolean =
        rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
}
