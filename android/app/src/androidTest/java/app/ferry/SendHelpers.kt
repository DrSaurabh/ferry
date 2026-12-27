package app.ferry

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import app.ferry.core.upload.EngineState
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until

/** Shared steps of the sending tests (plan §4.14): media rows made by the shell, PC addresses, engine waits. */
object SendHelpers {
    class MediaRow(val id: Long, val uri: Uri, val owner: String?, val dateModifiedS: Long)

    val pcB: String get() = Probe.arg("pcB", "10.0.2.2:18766")
    val gpsName: String get() = Probe.arg("gpsName", "IMG_20250101_120000.jpg")

    fun hasLocationPermission() =
        Probe.context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The image the host pushed and scanned as the shell user (polls up to 60 s). */
    fun findImage(name: String, timeoutMs: Long = 60_000): MediaRow {
        val cr = Probe.context.contentResolver
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            cr.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.DATE_MODIFIED),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(name), null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val id = c.getLong(0)
                    return MediaRow(id, ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id), c.getString(1), c.getLong(2))
                }
            }
            check(System.currentTimeMillis() < deadline) { "$name never appeared in MediaStore" }
            Thread.sleep(500)
        }
    }

    val device: UiDevice get() = UiDevice.getInstance(Probe.instrumentation)

    /** A shell command as the shell user (dumpsys, am start, run-as); its output. */
    fun shell(cmd: String): String {
        val pfd = Probe.instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /**
     * The checksum of a file as the shell reads it. Hashed here: Android 7 has no `sha256sum`, and a command that isn't there
     * ends its whole system process (`UiAutomationConnection` throws there), which later classes then stumble over.
     */
    fun shellSha(path: String): String = ParcelFileDescriptor.AutoCloseInputStream(Probe.instrumentation.uiAutomation.executeShellCommand("cat $path"))
        .use { Probe.sha256(it.readBytes()) }

    /** Screen on again after `UiDevice.sleep()`, keyguard (no PIN on the emulator) dismissed for later classes. */
    fun wakeAndUnlock() {
        device.wakeUp()
        shell("wm dismiss-keyguard")
        Thread.sleep(500)
        Probe.record("screen_on_again", device.isScreenOn)
    }

    /** The RingLog contains [text] (app events such as "share activity destroyed"). */
    fun logged(text: String): Boolean = AppGraph.ringLog.snapshot().any { it.contains(text) }

    /**
     * Polling wait without a Compose test rule (Ph5a B50): the rule's test frame clock ran layout off the main thread
     * while the Transfer screen collected the engine's state from IO, crashing the app. On timeout the state, the
     * RingLog and a screenshot go to the job log.
     */
    fun waitUntil(what: String, timeoutMs: Long, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) {
                Probe.record("wait_failed", "$what; state=${AppGraph.connection.state.value}")
                for (line in AppGraph.ringLog.snapshot().takeLast(40)) Probe.record("ringlog", line)
                runCatching { Shots.take("fail-" + what.filter { it.isLetterOrDigit() }.take(30)) }
                throw AssertionError("timed out after $timeoutMs ms waiting for $what")
            }
            Thread.sleep(100)
        }
    }

    /**
     * 2.3 (Ph45): to the PC of this test. In a class with two PCs the state still shows the first one for a moment, and a
     * send now stays with the PC it was started for (in 2.2 it went on to the next one by itself).
     */
    fun waitConnected() = waitUntil("connected", 30_000) {
        val c = AppGraph.connection.state.value as? ConnectionState.Connected
        c != null && AppGraph.prefs.manual.let { it == null || it == c.api.base }
    }

    /** Text on screen (UiAutomator; substring). */
    fun waitText(text: String, timeoutMs: Long = 30_000): Unit {
        // Ph27a (B280): a Compose text that changed in place can stay stale in UiAutomation's node cache (API 34);
        // after 3 s the cache is dropped before each look (the text must still really be on screen).
        val start = System.currentTimeMillis()
        waitUntil("text '$text'", timeoutMs) {
            if (System.currentTimeMillis() - start > 3_000 && android.os.Build.VERSION.SDK_INT >= 34) {
                runCatching { androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache() }
            }
            device.hasObject(By.textContains(text))
        }
    }

    /** Drops UiAutomation's node cache (API 34+; B244, B280, B289): the next look reads the screen afresh. */
    fun clearNodeCache() {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            runCatching { androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache() }
        }
    }

    /**
     * Ph27a (B289): whether [sel] is on screen now, read afresh: a node that left the window in place (the PC search
     * field after Back, run 49415646008 attempt 2) stayed in the cache for 10 s while the screenshot showed it gone.
     */
    fun hasFresh(sel: androidx.test.uiautomator.BySelector): Boolean {
        clearNodeCache()
        return device.hasObject(sel)
    }

    /** Lets the last frame reach the screen before a screenshot. */
    fun settle() {
        device.waitForIdle()
        Thread.sleep(700)
    }

    /** Waits on the published engine state. */
    fun waitTransfer(what: String, timeoutMs: Long = 60_000, cond: (EngineState?) -> Boolean) {
        try {
            waitUntil(what, timeoutMs) { cond(AppGraph.transfers.state.value) }
        } finally {
            Probe.record("transfer_state", AppGraph.transfers.state.value?.let { "${it.phase} ${it.items.map { r -> r.status }} ${it.summary}" })
        }
    }

    /**
     * Taps a button by its text through UiAutomator (real input events, no Compose test rule; B48/B50).
     */
    fun tap(text: String, timeoutMs: Long = 10_000) {
        // Ph14 (B-row in the build log): a node that went stale between find and click (the album list recomposed,
        // run 46224246578) throws before anything is clicked, so it is looked up again, as clickDesc does.
        repeat(3) { i ->
            val o = findText(text, timeoutMs)
            try {
                checkNotNull(o) { "no '$text' on screen" }.click()
                return
            } catch (e: androidx.test.uiautomator.StaleObjectException) {
                Probe.record("stale_retry", "$text #${i + 1}")
                Thread.sleep(300)
            }
        }
        throw AssertionError("'$text' kept going stale")
    }

    /** 2.3 Ph46: on a small screen (API 25 image, 320×640) a row of a list may be below the edge: swipe up to it. */
    fun scrollToText(text: String) {
        repeat(4) {
            if (hasFresh(By.text(text))) return
            device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 2, 20)
            device.waitForIdle()
        }
    }

    /**
     * Ph27a (B280): a node with exactly [text], or null after [timeoutMs]. On API 34 UiAutomation's node cache can keep
     * a Compose node's old text after only that text changed (BackEverywhereTest:101 — the album chip still read
     * "AlbumB ▾" for 10 s after the top Back reopened All photos; app log: album all, no exit; the same cache as B244).
     * After 3 s the cache is dropped before each further look (the node must still really be on screen); a find that
     * needed it is recorded, a miss leaves a screenshot.
     */
    fun findText(text: String, timeoutMs: Long = 10_000): androidx.test.uiautomator.UiObject2? {
        val end = System.currentTimeMillis() + timeoutMs
        device.wait(Until.findObject(By.text(text)), minOf(timeoutMs, 3_000))?.let { return it }
        while (System.currentTimeMillis() < end) {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                runCatching { androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache() }
            }
            device.wait(Until.findObject(By.text(text)), 1_000)?.let {
                Probe.record("cache_retry", "'$text' found only after clearCache")
                return it
            }
        }
        runCatching { Shots.take("fail-text-" + text.filter { it.isLetterOrDigit() }.take(20)) }
        return null
    }

    /**
     * A picker cell by its content description (the file name), scrolling the grid up a few times if it is not on
     * screen (Ph6). UiAutomator, no Compose test rule (B50).
     */
    fun findDesc(desc: String, timeoutMs: Long = 15_000): androidx.test.uiautomator.UiObject2 {
        device.wait(Until.findObject(By.desc(desc)), timeoutMs)?.let { return it }
        repeat(6) {
            val w = device.displayWidth
            val h = device.displayHeight
            device.swipe(w / 2, h * 3 / 4, w / 2, h / 3, 20)
            device.wait(Until.findObject(By.desc(desc)), 1_500)?.let { return it }
        }
        Probe.record("wait_failed", "no cell '$desc'")
        runCatching { Shots.take("fail-desc-" + desc.filter { it.isLetterOrDigit() }.take(20)) }
        throw AssertionError("no '$desc' on screen")
    }

    /**
     * Clicks a picker cell; a node that went stale (the cell recomposed, B57) throws before anything is clicked,
     * so it is looked up again and clicked once.
     */
    fun clickDesc(desc: String) {
        repeat(3) { i ->
            try {
                findDesc(desc).click()
                return
            } catch (e: androidx.test.uiautomator.StaleObjectException) {
                Probe.record("stale_retry", "$desc #${i + 1}")
                Thread.sleep(300)
            }
        }
        throw AssertionError("'$desc' kept going stale")
    }

    /**
     * 2.2 (Ph24a, P21/U1): picks a picker cell the Gallery way — a long-press when the picker is not in selection
     * mode (it selects the cell and starts the mode), a tap when it is (taps toggle). A plain tap outside selection
     * mode opens the preview instead (2.1 tests that tapped to pick use this).
     */
    fun pick(desc: String) {
        // Main run 49136922238: once a long-press picked nothing (CastLoopbackTest, attempt 1). The pick count must
        // change; otherwise the gesture is tried once more (as a tap or long-press for the mode shown then).
        repeat(2) { i ->
            val before = app.ferry.ui.phone.send.SendProbe.picks
            if (app.ferry.ui.phone.send.SendProbe.selecting) clickDesc(desc) else longClickDesc(desc)
            val end = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < end) {
                if (app.ferry.ui.phone.send.SendProbe.picks != before) return
                Thread.sleep(100)
            }
            Probe.record("pick_retry", "$desc #${i + 1} picks=$before")
        }
    }

    /** Ph14 (U3): the finished Transfer title for the current state, "Done — N sent to <PC> (· M already on the PC)". */
    fun doneTitle(): String {
        val s = AppGraph.transfers.state.value!!
        val w = app.ferry.ui.common.TransferWords(Probe.context.resources)
        return w.summary(s.summary!!, w.pcName(s), s.deviceType)
    }

    /** Long-press on a picker cell (2.2: selects it, P21); stale nodes are looked up again. */
    fun longClickDesc(desc: String) {
        repeat(3) { i ->
            try {
                findDesc(desc).longClick()
                return
            } catch (e: androidx.test.uiautomator.StaleObjectException) {
                Probe.record("stale_retry", "long $desc #${i + 1}")
                Thread.sleep(300)
            }
        }
        throw AssertionError("'$desc' kept going stale")
    }

    /**
     * Taps [sel] until [done] holds (Ph13, B141/B142): after leaving Settings, the next screen's top Back / ⋮ node
     * stayed stale or its click got no answer for a while (runs 45489801982, 45494643731). Each try finds the node
     * afresh and taps the centre of its bounds as a real touch; up to 4 tries, each waiting 5 s for [done]. On failure
     * the focused window and a screenshot go to the job log.
     */
    fun tapUntil(what: String, sel: androidx.test.uiautomator.BySelector, uiSel: androidx.test.uiautomator.UiSelector, done: () -> Boolean) {
        repeat(4) { i ->
            // Ph27a (B289): after a PC folder's list was replaced in place (top Back Photos → T:), UiAutomation's node
            // cache (API 34, as B244/B280) kept the old rows: "Photos" was on screen but not found for 4 × 10 s (run
            // 49415646008; app log: fs.list ok, no tap reached the app). After 3 s the cache is dropped before each
            // further look; the node must still really be on screen.
            var o = device.wait(Until.findObject(sel), 3_000)
            val end0 = System.currentTimeMillis() + 7_000
            while (o == null && System.currentTimeMillis() < end0) {
                clearNodeCache()
                o = device.wait(Until.findObject(sel), 1_000)
                if (o != null) Probe.record("cache_retry", "$what found only after clearCache")
            }
            if (o != null) {
                try {
                    val r = o.visibleBounds
                    device.click(r.centerX(), r.centerY())
                } catch (e: androidx.test.uiautomator.StaleObjectException) {
                    // Run 45498110424: the node went stale on every find; the older API reads the bounds at once.
                    val r = runCatching { device.findObject(uiSel).bounds }.getOrNull()
                    Probe.record("stale_retry", "$what #${i + 1} bounds=$r")
                    if (r != null && !r.isEmpty) device.click(r.centerX(), r.centerY())
                }
            }
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end) {
                if (done()) return
                Thread.sleep(100)
            }
            Probe.record("tap_retry", "$what #${i + 1} found=${o != null}")
        }
        Probe.record("tap_failed", "$what; focus=" + shell("dumpsys window").lineSequence().filter { it.contains("mCurrentFocus") || it.contains("mFocusedApp") }.joinToString(" | ").trim())
        runCatching { Shots.take("fail-tap-" + what.filter { it.isLetterOrDigit() }.take(20)) }
        throw AssertionError("tapping $what had no effect")
    }

    /** Engine runs that have finished so far (each logs "finished: Summary(…)"), to wait for the next one. */
    fun finishedRuns(): Int = AppGraph.ringLog.snapshot().count { it.contains(" engine finished:") }
}
