package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.media.PickerMode
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.send.PreviewProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite, Ph14 (P12, M24), adapted in 2.2 (Ph24a, U1/P21, M236c: a tap opens the preview, a long-press no
 * longer does): a tap on the video opens the preview overlay over the grid (bottom bar hidden), the video plays and
 * the info line reads "<w>×<h> · <length> · <class>"; the round tick picks it without leaving; Back returns to the
 * grid with the pick kept and the player released. With nothing picked, a tap on a photo opens its preview without
 * picking it; a pinch zoom changes the scale; the top ← closes it. Uses the cast media pushed for `CastLoopbackTest`
 * (CAST_60s.mp4, CAST_1…3.jpg). Checks on app state.
 */
@RunWith(AndroidJUnit4::class)
class PreviewTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device

    private fun bar(sc: androidx.test.core.app.ActivityScenario<MainActivity>): Boolean {
        var v = true
        sc.onActivity { v = it.tabs!!.barVisible }
        return v
    }

    @Test
    fun previewVideoAndPhotoKeepPicks() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc) // Ph23: the picker is the Send tab's root
            val picker = Screen.Picker(PickerMode.Send)
            PhoneNav.waitScreen(sc, picker)

            // Tap on the video → the preview overlay, plays, info line "<w>×<h> · <length> · <class>" (M236c).
            SendHelpers.clickDesc("CAST_60s.mp4")
            SendHelpers.waitUntil("video preview open", 10_000) { PreviewProbe.open }
            assertEquals("the overlay is not a screen (the grid stays under it)", picker, PhoneNav.screen(sc))
            assertFalse("no bottom bar over the preview", bar(sc))
            SendHelpers.waitUntil("preview video plays", 30_000) { PreviewProbe.videoPlaying }
            val line = By.text(java.util.regex.Pattern.compile("\\d+×\\d+ · \\d+:\\d\\d · \\S+"))
            SendHelpers.waitUntil("preview line '<w>×<h> · <length> · <class>' (M236c)", 10_000) { d.hasObject(line) }
            Probe.record("preview_line", d.findObject(line)?.text)
            assertTrue("the tap picked nothing", PhoneNav.selection(sc).isEmpty())
            // The round tick picks the item without leaving (design §3.3).
            val select = ctx.getString(R.string.preview_select)
            SendHelpers.tapUntil("preview tick", By.desc(select), UiSelector().description(select)) { PhoneNav.selection(sc) == listOf("CAST_60s.mp4") }
            assertTrue("still in the preview", PreviewProbe.open)
            SendHelpers.settle()
            Shots.take("preview-video")
            d.pressBack()
            SendHelpers.waitUntil("Back from the video preview → grid", 10_000) { !PreviewProbe.open }
            SendHelpers.waitUntil("player released", 10_000) { !PreviewProbe.videoPlaying }
            assertTrue("bar back", bar(sc))
            PhoneNav.waitSelection(sc, "CAST_60s.mp4")

            // Nothing picked: a tap on a photo → its preview (not picked); pinch zoom changes the scale.
            PhoneNav.picker(sc).clear("clear")
            SendHelpers.waitUntil("selection mode off", 5_000) { !app.ferry.ui.phone.send.SendProbe.selecting }
            SendHelpers.clickDesc("CAST_3.jpg")
            SendHelpers.waitUntil("photo preview open", 10_000) { PreviewProbe.open }
            SendHelpers.settle()
            val before = PreviewProbe.photoScale
            val root = d.findObject(By.res("android", "content"))
            root.pinchOpen(0.8f, 1_000)
            SendHelpers.waitUntil("pinch zoom changed the scale", 5_000) { PreviewProbe.photoScale > before + 0.2f }
            Probe.record("preview_photo_scale", PreviewProbe.photoScale)
            SendHelpers.settle()
            Shots.take("preview-photo-zoomed")
            val back = ctx.getString(R.string.back)
            SendHelpers.tapUntil("preview ←", By.desc(back), UiSelector().description(back)) { !PreviewProbe.open }
            assertEquals(picker, PhoneNav.screen(sc))
            assertTrue("the tap picked nothing", PhoneNav.selection(sc).isEmpty())
            SendHelpers.waitUntil("preview open/close logged", 5_000) {
                SendHelpers.logged("preview event=open") && SendHelpers.logged("preview event=close")
            }
            PhoneNav.picker(sc).reset()
        }
    }
}
