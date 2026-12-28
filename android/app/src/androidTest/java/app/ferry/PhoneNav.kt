package app.ferry

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.media.PickerMode
import app.ferry.probe.Probe
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.send.PickerViewModel

/**
 * Ph13 helpers for the Back tests: the top screen and the picker's state read from the app (B57: UiAutomator's view of
 * Compose text can lag, so assertions are on app state; text is only used to find what to tap).
 */
object PhoneNav {
    private val ctx get() = Probe.context
    val topBack: String get() = "← " + ctx.getString(R.string.back)
    val more: String get() = ctx.getString(R.string.wrong_more)

    fun screen(sc: ActivityScenario<MainActivity>): Screen? {
        var s: Screen? = null
        sc.onActivity { s = it.nav?.current }
        return s
    }

    /** 2.3 Ph57: ⋮ on the row of [name] in a folder of another device: its sheet (a tap shows the file itself). */
    fun openSheet(name: String) {
        val more = ctx.getString(R.string.pc_row_more, name)
        SendHelpers.tapUntil("⋮ of $name", androidx.test.uiautomator.By.desc(more), androidx.test.uiautomator.UiSelector().description(more)) {
            app.ferry.ui.phone.pc.PcProbe.sheetFor == name
        }
    }

    fun waitScreen(sc: ActivityScenario<MainActivity>, want: Screen, what: String = "screen $want") =
        SendHelpers.waitUntil(what, 10_000) { screen(sc) == want }

    /** 2.2 (Ph23, N1): the Send tab's root (the 2.1 Home is gone; the app starts here). */
    val sendRoot: Screen = Screen.Picker(PickerMode.Send)

    fun tab(sc: ActivityScenario<MainActivity>): app.ferry.ui.nav.Tab? {
        var t: app.ferry.ui.nav.Tab? = null
        sc.onActivity { t = it.tabs?.current }
        return t
    }

    /** The Send tab's root is showing (the 2.1 tests' "Home"). */
    fun waitSend(sc: ActivityScenario<MainActivity>, what: String = "Send tab root") =
        SendHelpers.waitUntil(what, 10_000) { tab(sc) == app.ferry.ui.nav.Tab.Send && screen(sc) == sendRoot }

    /** Selects [t] in the app (no tap): tests that only need to be on a tab. */
    fun select(sc: ActivityScenario<MainActivity>, t: app.ferry.ui.nav.Tab) {
        sc.onActivity { it.tabs!!.select(t, from = "test") }
        SendHelpers.waitUntil("tab $t", 10_000) { tab(sc) == t }
    }

    fun tabLabel(t: app.ferry.ui.nav.Tab): String = ctx.getString(
        when (t) {
            app.ferry.ui.nav.Tab.Send -> R.string.tab_send
            app.ferry.ui.nav.Tab.Pc -> R.string.tab_pc
            app.ferry.ui.nav.Tab.Tv -> R.string.tab_tv
            app.ferry.ui.nav.Tab.More -> R.string.tab_more
        },
    )

    /**
     * The picker's big "Send N" button (2.2 Ph24a, design §3.1; Ph23 tapped the lowest "Send", which is also the tab
     * title and the bar label). "Send N" is the only text of that form on the screen.
     */
    fun tapPickerSend() {
        val d = SendHelpers.device
        val label = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(ctx.getString(R.string.picker_send_n, 0)).replace("0", "\\E\\d+\\Q"))
        SendHelpers.waitUntil("picker Send N button", 10_000) { SendHelpers.hasFresh(By.text(label)) } // B400: stale node cache (B289)
        val r = d.findObjects(By.text(label)).mapNotNull { runCatching { it.visibleBounds }.getOrNull() }.maxBy { it.centerY() }
        d.click(r.centerX(), r.centerY())
    }

    /**
     * Taps [t]'s label in the bottom bar (the lowest node with that text: the Send tab's title is "Send" too, the More
     * tab's "More") until that tab is current.
     */
    fun tapTab(sc: ActivityScenario<MainActivity>, t: app.ferry.ui.nav.Tab) {
        val label = tabLabel(t)
        val d = SendHelpers.device
        repeat(4) { i ->
            SendHelpers.settle()
            val nodes = runCatching { d.findObjects(By.text(label)) }.getOrDefault(emptyList())
            val r = nodes.mapNotNull { runCatching { it.visibleBounds }.getOrNull() }.maxByOrNull { it.centerY() }
            if (r != null) d.click(r.centerX(), r.centerY())
            if (runCatching { SendHelpers.waitUntil("tab $t after tap ${i + 1}", 3_000) { tab(sc) == t } }.isSuccess) return
        }
        SendHelpers.waitUntil("tab $t", 1_000) { tab(sc) == t }
    }

    fun picker(sc: ActivityScenario<MainActivity>, mode: PickerMode = PickerMode.Send): PickerViewModel {
        var vm: PickerViewModel? = null
        sc.onActivity { a -> vm = ViewModelProvider(a)["picker-$mode", PickerViewModel::class.java] }
        return checkNotNull(vm)
    }

    /** The picked file names, in library order (2.2 PickSet, design §3.2). */
    fun selection(sc: ActivityScenario<MainActivity>): List<String?> {
        val vm = picker(sc)
        return vm.selection.value.map { vm.library.value.byId[it]?.name }
    }

    fun waitSelection(sc: ActivityScenario<MainActivity>, vararg want: String) {
        try {
            // 2.2: picks are kept in library order (PickSet), not pick order: compared as a set here.
            SendHelpers.waitUntil("selection ${want.toList()}", 15_000) { selection(sc).toSet() == want.toSet() && selection(sc).size == want.size }
        } finally {
            Probe.record("picker_selection", selection(sc))
        }
    }

    /** The ⋮ of the top bar is on screen (L4, CP138). */
    fun waitOverflow(name: String) =
        SendHelpers.waitUntil("⋮ on $name", 10_000) { SendHelpers.device.hasObject(By.desc(more)) }

    /** Taps the top Back until [done] (the expected result) holds. */
    fun tapTopBack(done: () -> Boolean) {
        SendHelpers.settle() // the screen just pushed may still be replacing the previous one
        SendHelpers.tapUntil("top Back", By.text(topBack), UiSelector().text(topBack), done)
    }

    /** Opens ⋮ (its "Feedback" item shows). */
    fun tapMore() {
        SendHelpers.settle()
        val item = ctx.getString(R.string.wrong_menu)
        SendHelpers.tapUntil("⋮", By.desc(more), UiSelector().description(more)) { SendHelpers.device.hasObject(By.text(item)) }
    }

    /**
     * Scrolls a scrolling screen (Settings) until a node with [text] is on screen (Ph19: Settings › About; B194).
     * Ph22a (B244): phases, each recorded so a miss says which ones moved the screen: (1) the accessibility scroll
     * action on the screen's scrollable (no gesture, no fling), each check also after dropping UiAutomation's node
     * cache; (2) UiObject2.scroll on the scrollable; (3) slow swipes up only (no swipe back down: a miss must leave the
     * screen where the scrolling got it, and no D-pad, which focused the address field and opened the keyboard).
     */
    fun scrollToText(text: String) {
        val d = SendHelpers.device
        val notes = mutableListOf<String>()
        fun seen(): Boolean {
            d.waitForIdle()
            if (d.wait(androidx.test.uiautomator.Until.hasObject(By.text(text)), 700) == true) return true
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                runCatching { androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache() }
                if (d.wait(androidx.test.uiautomator.Until.hasObject(By.text(text)), 700) == true) {
                    notes += "found only after clearCache"
                    return true
                }
            }
            return false
        }
        fun texts() = runCatching { d.findObjects(By.textStartsWith("")).mapNotNull { it.text }.joinToString(" | ") }.getOrDefault("?")
        fun done(phase: String): Boolean {
            Probe.record("scroll_found", "$text by $phase ${notes.joinToString("; ")}")
            return true
        }
        if (seen() && done("none")) return
        val a11y = mutableListOf<String>()
        repeat(6) {
            a11y += a11yScrollForward()
            Thread.sleep(500)
            if (seen() && done("a11y $a11y")) return
        }
        notes += "after a11y $a11y: ${texts()}"
        runCatching { app.ferry.probe.Shots.take("scroll-a11y") }
        repeat(4) {
            val ok = runCatching { d.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 0.8f) }
            notes += "uiobject2 scroll=${ok.getOrNull() ?: ok.exceptionOrNull()?.javaClass?.simpleName}"
            Thread.sleep(500)
            if (seen() && done("uiobject2")) return
        }
        val x = d.displayWidth / 2
        repeat(6) {
            d.swipe(x, d.displayHeight * 7 / 10, x, d.displayHeight * 3 / 10, 40)
            Thread.sleep(500)
            if (seen() && done("swipe")) return
        }
        runCatching { app.ferry.probe.Shots.take("scroll-miss") }
        check(d.hasObject(By.text(text))) {
            val scrollable = runCatching { d.findObjects(By.scrollable(true)).map { it.visibleBounds.toShortString() } }.getOrDefault(emptyList())
            val ime = runCatching { d.executeShellCommand("dumpsys input_method").lines().firstOrNull { "mInputShown" in it }?.trim() }.getOrNull()
            "'$text' not found after scrolling; scrollables=$scrollable ime=$ime display=${d.displayWidth}x${d.displayHeight}; " +
                notes.joinToString(" // ") + " // at the end on screen: ${texts()}"
        }
    }

    /** ACTION_SCROLL_FORWARD on the first scrollable node of the active window (Compose `verticalScroll`). */
    private fun a11yScrollForward(): String {
        val root = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return "no_root"
        fun find(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isScrollable) return n
            for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
            return null
        }
        val node = find(root) ?: return "no_scrollable"
        val r = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        val ok = node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        return "${if (ok) "T" else "F"}${r.toShortString()}"
    }

    /** Settings › About (Ph19): Settings must be showing; taps "About Ferry" until the About screen shows. */
    fun openAbout(sc: ActivityScenario<MainActivity>) {
        val label = ctx.getString(R.string.settings_about)
        scrollToText(label)
        SendHelpers.tapUntil("About Ferry", By.text(label), UiSelector().text(label)) { screen(sc) == Screen.About }
        waitScreen(sc, Screen.About)
    }

    fun discardText(n: Int): String = ctx.resources.getQuantityString(R.plurals.discard_picks, n, n)
}
