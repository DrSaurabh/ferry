package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.media.PickerMode
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite. Adapted in 2.2 (Ph24a, M233; was Ph13 B1/H59 "Discard N picks?"): Back in selection mode leaves it
 * and clears the picks with a 5 s "N picks cleared · Undo" — no question. Undo brings every pick back; without Undo
 * they stay cleared (`pick op=clear src=back`, `select.mode state=off via=back`), and the next Back at the Send root
 * leaves Ferry. The next visit starts empty.
 */
@RunWith(AndroidJUnit4::class)
class PickerDiscardTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private fun cleared(n: Int) = ctx.resources.getQuantityString(R.plurals.picks_cleared, n, n)

    @Test
    fun backInSelectionModeClearsWithUndo() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val picker = Screen.Picker(PickerMode.Send)
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            SendHelpers.pick("PICK_A2.jpg")
            SendHelpers.pick("PICK_A3.jpg")
            PhoneNav.waitSelection(sc, "PICK_A2.jpg", "PICK_A3.jpg")

            d.pressBack()
            SendHelpers.waitUntil("Back cleared the picks", 5_000) { PhoneNav.selection(sc).isEmpty() }
            SendHelpers.waitText(cleared(2))
            SendHelpers.settle()
            Shots.take("tour-discard-picks")
            SendHelpers.waitUntil("clear logged", 5_000) {
                SendHelpers.logged("pick op=clear count=0 n=2 src=back") && SendHelpers.logged("select.mode state=off via=back")
            }
            SendHelpers.tap(ctx.getString(R.string.undo))
            PhoneNav.waitSelection(sc, "PICK_A2.jpg", "PICK_A3.jpg")
            SendHelpers.waitUntil("undo logged", 5_000) { SendHelpers.logged("pick op=undo count=2 n=2 src=back") }
            assertEquals(picker, PhoneNav.screen(sc))
            assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, sc.state)

            // Without Undo the picks stay cleared once the 5 s are over; the next Back leaves Ferry.
            d.pressBack()
            SendHelpers.waitUntil("Back cleared the picks again", 5_000) { PhoneNav.selection(sc).isEmpty() }
            SendHelpers.waitUntil("Undo gone after 5 s", 10_000) { !d.hasObject(By.text(cleared(2))) }
            assertTrue("still cleared", PhoneNav.selection(sc).isEmpty())
            assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, sc.state)
            d.pressBack()
            SendHelpers.waitUntil("Back without picks at the Send root leaves Ferry", 10_000) { sc.state != androidx.lifecycle.Lifecycle.State.RESUMED }
        }
        // Next start begins empty; Back without picks leaves at once.
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            assertTrue("next visit starts empty", PhoneNav.picker(sc).selection.value.isEmpty())
            d.pressBack()
            SendHelpers.waitUntil("Back without picks leaves Ferry", 10_000) { sc.state != androidx.lifecycle.Lifecycle.State.RESUMED }
            Probe.record("picker_discard", "ok")
        }
    }
}
