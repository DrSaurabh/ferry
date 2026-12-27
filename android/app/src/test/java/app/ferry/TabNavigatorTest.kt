package app.ferry

import app.ferry.media.PickerMode
import app.ferry.ui.nav.BackResult
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.nav.TabNavigator
import app.ferry.ui.nav.logName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** N1 (design §2.1, plan Ph23): the Back rules table of the phone's tabs, per-tab stacks, the bar, the log lines. */
class TabNavigatorTest {
    private val lines = mutableListOf<String>()
    private var left = 0

    private fun tabs(welcome: Boolean = false) = TabNavigator(
        welcome = welcome,
        onScreen = { lines += "screen name=$it" },
        onBack = { s, r -> lines += "back screen=$s result=$r" },
        onTab = { n, f -> lines += "tab name=$n from=$f" },
    ).also { it.onLeave = { left++ } }

    private val send = Screen.Picker(PickerMode.Send)

    @Test fun startsOnSendWithItsRoots() {
        val t = tabs()
        assertEquals(Tab.Send, t.current)
        assertEquals(send, t.screen)
        assertEquals(listOf("screen name=picker_send"), lines)
        assertEquals(Screen.PcRoot, TabNavigator.root(Tab.Pc)) // Ph27a: the explorer (was From PC)
        assertEquals(Screen.Controller, TabNavigator.root(Tab.Tv))
        assertEquals(Screen.More, TabNavigator.root(Tab.More))
        assertTrue(t.barVisible)
    }

    @Test fun backTable() {
        // At a tab root other than Send → Send; at the Send root → leave Ferry.
        for (tab in listOf(Tab.Pc, Tab.Tv, Tab.More)) {
            val t = tabs()
            t.select(tab)
            assertEquals(BackResult.ToSend, t.back())
            assertEquals(Tab.Send, t.current)
            assertEquals(0, left)
        }
        val t = tabs()
        assertEquals(BackResult.LeaveApp, t.back())
        assertEquals(1, left)
        assertTrue(lines.last(), lines.last() == "back screen=picker_send result=left_app")
    }

    @Test fun deepBackPopsTheCurrentTabOnly() {
        val t = tabs()
        t.select(Tab.More)
        t.nav.push(Screen.Settings)
        t.nav.push(Screen.About)
        t.select(Tab.Pc)
        t.nav.push(Screen.Settings) // "Enter address" from the PC tab
        assertEquals(BackResult.Popped, t.back())
        assertEquals(Screen.PcRoot, t.screen)
        t.select(Tab.More)
        assertEquals("the More stack survived the switch", Screen.About, t.screen)
        assertEquals(BackResult.Popped, t.back())
        assertEquals(Screen.Settings, t.screen)
        assertEquals(BackResult.Popped, t.back())
        assertEquals(BackResult.ToSend, t.back())
        assertEquals(send, t.screen)
    }

    @Test fun screenRootBackGoesThroughTheTabs() {
        // The picker and controller handle Back themselves and call nav.back(): at the root the tab rule applies.
        val t = tabs()
        t.select(Tab.Tv)
        t.nav.back()
        assertEquals(Tab.Send, t.current)
        t.nav.back("discarded_picks")
        assertEquals(1, left)
        assertEquals("back screen=picker_send result=discarded_picks", lines.last())
    }

    @Test fun tappingTheCurrentTabGoesToItsRoot() {
        val t = tabs()
        t.select(Tab.More)
        t.nav.push(Screen.Settings)
        t.nav.push(Screen.About)
        lines.clear()
        assertFalse(t.select(Tab.More))
        assertEquals(Screen.More, t.screen)
        assertEquals(listOf("back screen=about result=tab_root", "screen name=settings", "back screen=settings result=tab_root", "screen name=more"), lines)
    }

    @Test fun barHiddenForWelcomeTransferAndPreview() {
        val t = tabs(welcome = true)
        assertEquals(Screen.Welcome, t.screen)
        assertFalse(t.barVisible)
        t.welcomeDone()
        assertEquals(send, t.screen)
        assertTrue(t.barVisible)
        t.nav.push(Screen.Transfer)
        assertFalse(t.barVisible)
        t.nav.home() // "Done" → back to the tab it came from
        assertEquals(send, t.screen)
        assertTrue(t.barVisible)
        for (s in listOf(Screen.Guide, Screen.GuideHelp)) { // 2.3 Ph58: full screen
            t.nav.push(s)
            assertFalse(t.barVisible)
            t.nav.pop()
            assertEquals(Tab.More, TabNavigator.tabOf(s))
        }
        assertTrue(t.barVisible)
        // Ph24a: the preview overlay is a layer over the Send tab's grid (design §3.3), not a screen.
        assertEquals(Tab.Send, t.tabOfNav(t.nav))
        t.setLayer(Tab.Send, true)
        assertFalse(t.barVisible)
        t.select(Tab.Pc, from = "open") // a notification opens another tab: its bar shows
        assertTrue(t.barVisible)
        t.select(Tab.Send)
        assertFalse(t.barVisible)
        t.setLayer(Tab.Pc, false) // another tab's "closed" leaves the Send layer alone
        assertFalse(t.barVisible)
        t.setLayer(Tab.Send, false)
        assertTrue(t.barVisible)
    }

    @Test fun tabLines() {
        val t = tabs()
        t.select(Tab.Pc)
        t.select(Tab.Tv, from = "open")
        t.back()
        t.select(Tab.Pc)
        assertEquals(
            listOf(
                "screen name=picker_send",
                "tab name=pc from=send", "screen name=pc",
                "tab name=tv from=open", "screen name=controller",
                "back screen=controller result=tab_send", "tab name=send from=back", "screen name=picker_send",
                "tab name=pc from=send", "screen name=pc",
            ),
            lines,
        )
        assertEquals("pc", Tab.Pc.logName)
        assertEquals("more", Screen.More.logName)
    }

    @Test fun notificationTabs() {
        assertEquals(Tab.Pc, TabNavigator.tabOf(Screen.FromPc))
        assertEquals(Tab.Pc, TabNavigator.tabOf(Screen.PcFolder(app.ferry.core.fs.FsLoc("T"))))
        assertEquals(Tab.Tv, TabNavigator.tabOf(Screen.Controller))
        assertEquals(Tab.Send, TabNavigator.tabOf(Screen.Transfer))
    }
}
