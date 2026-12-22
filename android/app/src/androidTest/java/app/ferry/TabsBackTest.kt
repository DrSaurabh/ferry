package app.ferry

import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite, Ph23 (N1, design §2.1): the bottom bar Send · PC · TV · More. Each tab root and a deep screen: Back
 * lands as §2.1 (tab root other than Send → Send; deep → the tab's previous screen); a tab keeps its stack while
 * another is shown; tapping the current tab goes to its root; picks survive tab switches; the bar hides on Transfer;
 * `tab name= from=` lines. Needs the PICK_ photos (`push_pick_photos`, above) and media access. App state checks (B57).
 */
@RunWith(AndroidJUnit4::class)
class TabsBackTest {
    // B263: the 5 s Undo is lengthened for UiAutomator (it can need longer to see and tap it); reset afterwards.
    @org.junit.Before fun longUndo() { app.ferry.ui.phone.send.UndoTime.ms = 60_000 }
    @org.junit.After fun resetUndo() { app.ferry.ui.phone.send.UndoTime.ms = app.ferry.ui.phone.send.UndoTime.DEFAULT_MS }

    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device

    @Test
    fun backAndTabsAsDesigned() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            for (t in Tab.entries) assertTrue("bar shows ${PhoneNav.tabLabel(t)}", d.hasObject(By.text(PhoneNav.tabLabel(t))))
            SendHelpers.settle()
            Shots.take("tabs-send")

            // ---- Each other tab's root: system Back → Send.
            for (t in listOf(Tab.Pc, Tab.Tv, Tab.More)) {
                PhoneNav.tapTab(sc, t)
                SendHelpers.settle()
                Shots.take("tabs-" + t.logName)
                d.pressBack()
                PhoneNav.waitSend(sc, "Back from the ${t.logName} tab's root → Send")
                Probe.record("tab_back_ok", t.logName)
            }
            SendHelpers.waitUntil("tab lines", 5_000) {
                SendHelpers.logged("tab name=pc from=send") && SendHelpers.logged("tab name=send from=back")
            }

            // ---- Deep in More: More › Settings; the stack survives a tab switch; Back pops it, then → Send.
            PhoneNav.tapTab(sc, Tab.More)
            val settings = ctx.getString(R.string.btn_settings)
            SendHelpers.tapUntil("Settings row", By.text(settings), UiSelector().text(settings)) { PhoneNav.screen(sc) == Screen.Settings }
            PhoneNav.waitScreen(sc, Screen.Settings)
            PhoneNav.tapTab(sc, Tab.Pc)
            PhoneNav.waitScreen(sc, Screen.PcRoot) // Ph27a: the explorer's root (was From PC)
            PhoneNav.tapTab(sc, Tab.More)
            assertEquals("the More tab kept its stack", Screen.Settings, PhoneNav.screen(sc))
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.More, "Back from Settings → More")
            assertEquals(Tab.More, PhoneNav.tab(sc))

            // ---- Tapping the current tab goes to its root.
            sc.onActivity { it.nav!!.push(Screen.About) }
            PhoneNav.waitScreen(sc, Screen.About)
            PhoneNav.tapTab(sc, Tab.More)
            PhoneNav.waitScreen(sc, Screen.More, "tap on the current tab → its root")
            d.pressBack()
            PhoneNav.waitSend(sc, "Back from More's root → Send")

            // ---- Picks survive a tab switch; the bar hides on Transfer and Done returns to the tab.
            SendHelpers.pick("PICK_A1.jpg")
            PhoneNav.waitSelection(sc, "PICK_A1.jpg")
            PhoneNav.tapTab(sc, Tab.Tv)
            PhoneNav.tapTab(sc, Tab.Send)
            PhoneNav.waitSelection(sc, "PICK_A1.jpg")
            sc.onActivity { it.nav!!.push(Screen.Transfer) }
            PhoneNav.waitScreen(sc, Screen.Transfer)
            // B400: the navigator says Transfer one frame before it is drawn; a Back in that frame still reached the
            // grid's own handler and cleared the pick (main #359: push 36.033, `pick op=clear src=back` 36.048).
            SendHelpers.waitText(ctx.getString(R.string.transfer_title), 10_000)
            var bar = true
            sc.onActivity { bar = it.tabs!!.barVisible }
            assertFalse("no bottom bar on Transfer", bar)
            d.pressBack()
            PhoneNav.waitSend(sc, "Back from Transfer → Send")
            PhoneNav.waitSelection(sc, "PICK_A1.jpg")

            // ---- 2.2 (Ph24a, M233; adapted from the 2.1 "Discard 1 pick?" question): Back at the Send root in
            // selection mode clears the pick with "1 pick cleared · Undo"; Undo brings it back; Ferry stays open.
            d.pressBack()
            SendHelpers.waitUntil("Back cleared the pick", 5_000) { PhoneNav.selection(sc).isEmpty() }
            SendHelpers.waitText(ctx.resources.getQuantityString(R.plurals.picks_cleared, 1, 1))
            SendHelpers.tap(ctx.getString(R.string.undo))
            PhoneNav.waitSelection(sc, "PICK_A1.jpg")
            assertEquals(Lifecycle.State.RESUMED, sc.state)
            PhoneNav.picker(sc).reset()
        }
    }
}
