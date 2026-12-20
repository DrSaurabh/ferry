package app.ferry

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import app.ferry.probe.Probe
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.RowFocus
import app.ferry.ui.tv.TvKeys
import app.ferry.ui.tv.TvViewModel

/**
 * Shared steps of the TV classes (Ph8a): the remote is `UiDevice.pressDPad*` / `pressBack`; what has focus is read
 * from the app's own state ([TvViewModel.current], set by the cards' `onFocusChanged`) and the back stack from
 * `MainActivity.nav`, not through a Compose test rule (the home screen refreshes the outbox from IO every 5 s, B50).
 */
class TvHelpers(private val sc: ActivityScenario<MainActivity>) {
    companion object {
        /**
         * A TV class starts as a remote user would: not in touch mode. Touch mode is global and survives the previous
         * class (TvInstallTest taps a dialog button through UiAutomator); in it, Compose refuses `requestFocus`, so no
         * card would have focus until the first key press (Ph8a run 2, B73). Call before launching.
         */
        fun leaveTouchMode() {
            Probe.instrumentation.setInTouchMode(false)
            Probe.record("touch_mode", "left")
        }

        /**
         * One remote key through UiAutomator, made robust against the emulator-tv flake (Ph11b–Ph15: D-pad keys that
         * never reached Ferry's window, no `key` line at all) [B164]: if no key-down reached `MainActivity` within 3 s
         * ([TvKeys.downs] unchanged), the window focus (`dumpsys window`) is recorded and the key pressed again (at
         * most 3 tries). A key that arrives is never repeated, so what the test then checks is unchanged.
         */
        fun remote(what: String, press: () -> Unit) {
            for (attempt in 1..3) {
                val before = TvKeys.downs.get()
                press()
                val end = System.currentTimeMillis() + 3_000
                while (System.currentTimeMillis() < end) {
                    if (TvKeys.downs.get() > before) {
                        if (attempt > 1) Probe.record("key_retry_ok", "$what on attempt $attempt")
                        return
                    }
                    Thread.sleep(50)
                }
                val focus = runCatching {
                    SendHelpers.shell("dumpsys window").lines()
                        .filter { "mCurrentFocus" in it || "mFocusedApp" in it || "mFocusedWindow" in it || "mInputMethodWindow" in it }
                        .joinToString(" | ") { it.trim() }.take(800)
                }.getOrElse { "dumpsys failed: $it" }
                val input = runCatching {
                    SendHelpers.shell("dumpsys input").lines()
                        .filter { l -> listOf("FocusedApplication", "FocusedWindow", "PendingEvent", "Dropped", "hasFocus=true", "InboundQueue").any { it in l } }
                        .joinToString(" | ") { it.trim() }.take(1200)
                }.getOrElse { "dumpsys input failed: $it" }
                // B253: is an input method (the on-screen keyboard) up and taking the keys?
                val ime = runCatching {
                    SendHelpers.shell("dumpsys input_method").lines()
                        .filter { l -> listOf("mInputShown", "mShowRequested", "mIsInputViewShown", "mCurFocusedWindow", "mServedView").any { it in l } }
                        .joinToString(" | ") { it.trim() }.take(600)
                }.getOrElse { "dumpsys input_method failed: $it" }
                Probe.record("key_lost", "$what attempt $attempt: windowFocused=${MainActivity.windowFocused} $focus ## $input ## ime: $ime")
                if (attempt < 3) {
                    // B170: bring Ferry's (singleTask) activity to the front again, which re-evaluates window focus.
                    Probe.record("key_lost_refocus", runCatching { SendHelpers.shell("am start -n app.ferry/.MainActivity").trim().take(200) }.getOrElse { "$it" })
                    Thread.sleep(1_500)
                    Probe.record("key_lost_after_refocus", "windowFocused=${MainActivity.windowFocused}")
                }
            }
            Probe.record("key_lost", "$what: never reached Ferry after 3 tries")
        }

        fun pressRemote(key: String) {
            val d = SendHelpers.device
            remote(key) {
                when (key) {
                    "right" -> d.pressDPadRight()
                    "left" -> d.pressDPadLeft()
                    "up" -> d.pressDPadUp()
                    "down" -> d.pressDPadDown()
                    "center", "ok" -> d.pressDPadCenter()
                    "back" -> d.pressBack()
                    else -> error(key)
                }
            }
        }
    }

    val vm: TvViewModel = run {
        var v: TvViewModel? = null
        sc.onActivity { a -> v = ViewModelProvider(a)[TvViewModel::class.java] }
        checkNotNull(v)
    }

    val current: RowFocus? get() = vm.current
    val title: String? get() = vm.currentTitle

    fun screen(): Screen? {
        var s: Screen? = null
        sc.onActivity { a -> s = a.nav?.current }
        return s
    }

    /** Shows [s] on top (Ph28a: the explorer until the TV home's Browse PC tile exists). */
    fun push(s: Screen) {
        sc.onActivity { a -> a.nav!!.push(s) }
    }

    /** Leaves the screen on top as Back would (no emulator key: Ph28b PdfFdTest's 20 rounds). */
    fun pop() {
        sc.onActivity { a -> a.nav!!.pop() }
    }

    fun stackSize(): Int {
        var n = 0
        sc.onActivity { a -> n = a.nav?.stack?.size ?: 0 }
        return n
    }

    fun describe() = "focus=${vm.current} '${vm.currentTitle}' banner=${vm.bannerFocused} screen=${screen()}"

    /** Waits for [cond] on the focus, recording the focus on every press (job log evidence). */
    fun waitFocus(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        SendHelpers.waitUntil("$what (${describe()})", timeoutMs, cond)
    }

    /** The outbox contains every name in [names] (the TV lists it every 5 s). */
    fun waitOutbox(vararg names: String) {
        SendHelpers.waitUntil("outbox lists ${names.toList()}", 30_000) {
            val have = vm.outbox.value?.files?.map { it.name }.orEmpty()
            names.all { it in have }
        }
    }

    /** From the first visit's focus (Videos card 0), moves right along [row] until the card titled [title] has focus. */
    fun focusCard(row: String, title: String) {
        waitFocus("a card focused", 20_000) { current != null }
        // Ph28a: the first visit focuses "Browse PC" (the PC row above Videos); Down to the wanted row.
        check(row == "videos" || row == "photos") { "focusCard supports videos and photos" }
        var n = 0
        while (current?.row != row) {
            check(n++ < 3) { "no $row row below ${describe()}" }
            val r = current?.row
            press("down") { it != null && it.row != r }
        }
        repeat(12) {
            if (this.title == title) return
            val i = current!!.index
            press("right") { it == RowFocus(row, i + 1) }
        }
        check(this.title == title) { "no card '$title' in $row (focus ${describe()})" }
    }

    /** Ph28a: Down from the focused card until [row] has the focus (the PC row is above Videos and Photos). */
    fun downToRow(row: String) {
        waitFocus("a card focused", 20_000) { current != null }
        var n = 0
        while (current?.row != row) {
            check(n++ < 4) { "no $row row below ${describe()}" }
            val r = current?.row
            press("down") { it != null && it.row != r }
        }
    }

    /** Moves left along the focused row to its first card. */
    fun focusFirstInRow() {
        while (current!!.index > 0) {
            val r = current!!.row
            val i = current!!.index
            press("left") { it == RowFocus(r, i - 1) }
        }
    }

    /** OK on the focused card; [expect] is the screen it must open. */
    fun ok(what: String, expect: (Screen?) -> Boolean) {
        pressRemote("center")
        SendHelpers.waitUntil(what, 10_000) { expect(screen()) }
    }

    /** Reads player / viewer state on the main thread (ExoPlayer must only be touched there). */
    fun <T> main(block: () -> T): T {
        var r: T? = null
        Probe.instrumentation.runOnMainSync { r = block() }
        @Suppress("UNCHECKED_CAST")
        return r as T
    }

    /** A remote key by key code (media keys, D-pad), as the Fire TV remote sends it. */
    fun key(code: Int) {
        remote("keycode $code") { SendHelpers.device.pressKeyCode(code) }
    }

    /** One key press, then the focus must have moved to [expect] (and still be there 400 ms later: no double move). */
    fun press(key: String, expect: (RowFocus?) -> Boolean) {
        val before = describe()
        pressRemote(key)
        waitFocus("after $key from $before") { expect(vm.current) }
        Thread.sleep(400)
        val after = describe()
        Probe.record("dpad", "$key: $before → $after")
        check(expect(vm.current)) { "focus moved on after $key: $after" }
    }
}
