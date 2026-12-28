package app.ferry.ui.nav

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.ferry.media.PickerMode

/** The phone's bottom bar (N1, design §2.1): Send · PC · TV · More. */
enum class Tab(val logName: String) { Send("send"), Pc("pc"), Tv("tv"), More("more") }

/** What a Back at a tab root did (design §2.1). */
enum class BackResult { Popped, ToSend, LeaveApp }

/**
 * 2.2 phone navigation (N1, design §2.1, plan §2.3): one [Navigator] (2.1 stack) per tab + the current tab. Each
 * tab keeps its stack while another tab is shown, so switching never loses place. Back pops the current tab; at a
 * tab root other than Send it switches to Send; at the Send root it leaves Ferry ([BackResult.LeaveApp]).
 * Logging: `tab name= from=` on every switch (`from` = the tab left, or `back` / `open` / `start`), plus the 2.1
 * `screen` / `back` lines of the tab navigators.
 */
class TabNavigator(
    start: Tab = Tab.Send,
    welcome: Boolean = false,
    private val onScreen: (String) -> Unit = {},
    private val onBack: (screen: String, result: String) -> Unit = { _, _ -> },
    private val onTab: (name: String, from: String) -> Unit = { _, _ -> },
) {
    /** The tab shown now. */
    var current: Tab by mutableStateOf(start)
        private set

    private val navs = HashMap<Tab, Navigator>()

    init {
        // A navigator logs its first screen when it is created: the start tab's now, the others when first selected.
        if (welcome) navs[Tab.Send] = newNav(Screen.Welcome)
        navFor(start)
    }

    /** The navigator of [tab] (created on first use). */
    fun navFor(tab: Tab): Navigator = navs.getOrPut(tab) { newNav(root(tab)) }

    /** The tab [n] belongs to (the current tab if it is none of them). */
    fun tabOfNav(n: Navigator): Tab = navs.entries.firstOrNull { it.value === n }?.key ?: current

    /** The current tab's navigator. */
    val nav: Navigator get() = navFor(current)

    /** The top screen of the current tab. */
    val screen: Screen get() = nav.current

    /**
     * The tab that shows a full-screen layer over its screen now (2.2 Ph24a: the Send tab's preview overlay, design
     * §3.3), or null. Set by the screen ([setLayer]); only that tab's bar is hidden by it.
     */
    var layer: Tab? by mutableStateOf(null)
        private set

    fun setLayer(tab: Tab, open: Boolean) {
        if (open) layer = tab else if (layer == tab) layer = null
    }

    /** Welcome / setup, Transfer, the reader, the guide and the full-screen layers (the preview overlay) hide the bottom bar (design §2.1). */
    val barVisible: Boolean get() = screen.let {
        it != Screen.Welcome && it != Screen.Transfer && it !is Screen.Reader && it !is Screen.Music && it != Screen.Guide && it != Screen.GuideHelp
    } && layer != current

    /**
     * The bottom bar (or a notification) selects [tab]. Tapping the current tab again goes back to its root
     * (`back result=tab_root` per screen left). Returns true when the tab changed.
     */
    fun select(tab: Tab, from: String? = null): Boolean {
        if (tab == current) {
            val n = nav
            while (n.stack.size > 1 && n.pop("tab_root")) Unit
            return false
        }
        val left = current
        current = tab
        onTab(tab.logName, from ?: left.logName)
        val existed = tab in navs
        val n = navFor(tab) // a new navigator logs its root itself
        if (existed) onScreen(n.current.logName) // `screen name=` for the screen now on top
        return true
    }

    /** Leaves Ferry (the activity finishes): Back at the Send root. */
    var onLeave: () -> Unit = {}

    /**
     * Back (system or top bar, one path H69; design §2.1): pops the current tab; at a tab root other than Send → Send;
     * at the Send root → leaves Ferry. [result] is the 2.1 `back result=` (e.g. `discarded_picks`, G5).
     */
    fun back(result: String = "popped"): BackResult {
        if (nav.pop(result)) return BackResult.Popped
        if (current != Tab.Send) {
            onBack(screen.logName, if (result == "popped") "tab_send" else result)
            select(Tab.Send, from = "back")
            return BackResult.ToSend
        }
        onBack(screen.logName, if (result == "popped") "left_app" else result)
        onLeave()
        return BackResult.LeaveApp
    }

    /** Setup finished: the Send tab's root replaces Welcome (the app starts on Send, design §2.1). */
    fun welcomeDone() {
        navFor(Tab.Send).replaceAll(root(Tab.Send))
    }

    private fun newNav(start: Screen) = Navigator(start, onScreen = onScreen, onBack = onBack).also { n ->
        n.rootBack = { r -> back(r) } // a screen's own Back at its tab's root (picker, controller)
    }

    companion object {
        /** Each tab's first screen. 2.2 Ph27a: the PC tab is the explorer's root (the 2.1 From PC list only for a 2.1 PC). */
        fun root(tab: Tab): Screen = when (tab) {
            Tab.Send -> Screen.Picker(PickerMode.Send)
            Tab.Pc -> Screen.PcRoot
            Tab.Tv -> Screen.Controller
            Tab.More -> Screen.More
        }

        /** The tab a screen opened from a notification belongs to (`open = fromPc | remote`). */
        fun tabOf(s: Screen): Tab = when (s) {
            Screen.FromPc, Screen.Received, Screen.PcRoot, is Screen.PcFolder, is Screen.Reader, is Screen.Music -> Tab.Pc
            Screen.Controller -> Tab.Tv
            Screen.More, Screen.Settings, Screen.About, Screen.SetupDevice, Screen.Guide, Screen.GuideHelp -> Tab.More
            else -> Tab.Send
        }
    }
}
