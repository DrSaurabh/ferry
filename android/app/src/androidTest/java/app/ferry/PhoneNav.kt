package app.ferry

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.media.PickerMode
import app.ferry.probe.Probe
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.PickerViewModel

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

    fun waitScreen(sc: ActivityScenario<MainActivity>, want: Screen, what: String = "screen $want") =
        SendHelpers.waitUntil(what, 10_000) { screen(sc) == want }

    fun picker(sc: ActivityScenario<MainActivity>, mode: PickerMode = PickerMode.Send): PickerViewModel {
        var vm: PickerViewModel? = null
        sc.onActivity { a -> vm = ViewModelProvider(a)["picker-$mode", PickerViewModel::class.java] }
        return checkNotNull(vm)
    }

    /** The picked file names, in pick order. */
    fun selection(sc: ActivityScenario<MainActivity>): List<String?> {
        val vm = picker(sc)
        return vm.selection.value.map { vm.library.value.byId[it]?.name }
    }

    fun waitSelection(sc: ActivityScenario<MainActivity>, vararg want: String) {
        try {
            SendHelpers.waitUntil("selection ${want.toList()}", 15_000) { selection(sc) == want.toList() }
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

    /** Opens ⋮ (its "Something's wrong" item shows). */
    fun tapMore() {
        SendHelpers.settle()
        val item = ctx.getString(R.string.wrong_menu)
        SendHelpers.tapUntil("⋮", By.desc(more), UiSelector().description(more)) { SendHelpers.device.hasObject(By.text(item)) }
    }

    /**
     * Swipes a scrolling screen (Settings) until a node with [text] is on screen (Ph19: Settings › About). B194: after
     * the first 6 swipes up it also swipes back down (a fling may have overshot, or the list was already at the end),
     * and every check waits for the UI to settle.
     */
    fun scrollToText(text: String) {
        val d = SendHelpers.device
        val x = d.displayWidth / 2
        // Ph22a: the Ferry Night Settings screen is taller (48 dp buttons) and swipes missed "About Ferry" in most
        // runs; first scroll the screen's own scrollable with the accessibility scroll action (no gesture, so no
        // fling and no child taking the drag), then fall back to the B194 swipes below.
        d.waitForIdle()
        if (d.wait(androidx.test.uiautomator.Until.hasObject(By.text(text)), 700) == true) return
        repeat(12) {
            if (!a11yScrollForward()) return@repeat
            Thread.sleep(400)
            d.waitForIdle()
            if (d.wait(androidx.test.uiautomator.Until.hasObject(By.text(text)), 700) == true) return
        }
        repeat(14) { i ->
            d.waitForIdle()
            if (d.wait(androidx.test.uiautomator.Until.hasObject(By.text(text)), 700) == true) return
            val up = i < 6 || i % 2 == 0
            if (up) d.swipe(x, d.displayHeight * 7 / 10, x, d.displayHeight * 3 / 10, 40)
            else d.swipe(x, d.displayHeight * 3 / 10, x, d.displayHeight * 7 / 10, 40)
            Thread.sleep(500)
        }
        // Last try: move keyboard focus down the screen (Compose brings the focused element into view).
        repeat(25) {
            if (d.hasObject(By.text(text))) return
            d.pressDPadDown()
            Thread.sleep(150)
        }
        if (d.wait(androidx.test.uiautomator.Until.hasObject(By.text(text)), 700) == true) return
        runCatching { app.ferry.probe.Shots.take("scroll-miss") }
        check(d.hasObject(By.text(text))) {
            val scrollable = runCatching { d.findObjects(By.scrollable(true)).map { it.visibleBounds.toShortString() } }.getOrDefault(emptyList())
            val ime = runCatching { d.executeShellCommand("dumpsys input_method").lines().firstOrNull { "mInputShown" in it }?.trim() }.getOrNull()
            "a11y scroll=$lastScroll scrollables=$scrollable ime=$ime display=${d.displayWidth}x${d.displayHeight}; " +
                run {
            val seen = runCatching { d.findObjects(By.textStartsWith("")).mapNotNull { it.text }.joinToString(" | ") }.getOrDefault("?")
            "'$text' not found after scrolling; on screen: $seen"
                }
        }
    }

    /** Diagnostics for a miss: what the last accessibility scroll did (found / performed). */
    @Volatile private var lastScroll = "none"

    /** ACTION_SCROLL_FORWARD on the first scrollable node of the active window (Compose `verticalScroll`). */
    private fun a11yScrollForward(): Boolean {
        val root = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return false
        fun find(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isScrollable) return n
            for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
            return null
        }
        val node = find(root)
        val ok = node?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
        lastScroll = if (node == null) "no_scrollable" else "performed=$ok class=${node.className}"
        return ok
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
