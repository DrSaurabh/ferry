package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.media.PickerMode
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.PreviewProbe
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite, Ph14 (P12, M24, B3 phone part): in the picker, two photos are picked; the ▶ badge of a video opens the
 * preview, the video plays (TextureView player) and the top line shows "<class> · <length>"; Back returns to the
 * picker with the 2 picks intact. A long-press on a photo opens its preview without picking it; a pinch zoom changes
 * the scale. Uses the cast media pushed for `CastLoopbackTest` (CAST_60s.mp4, CAST_1…3.jpg). Checks on app state.
 */
@RunWith(AndroidJUnit4::class)
class PreviewTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device

    @Test
    fun previewVideoAndPhotoKeepPicks() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitScreen(sc, Screen.Home)
            val picker = Screen.Picker(PickerMode.Send)
            SendHelpers.tap(ctx.getString(R.string.btn_send_photos))
            PhoneNav.waitScreen(sc, picker)
            SendHelpers.clickDesc("CAST_1.jpg")
            SendHelpers.clickDesc("CAST_2.jpg")
            PhoneNav.waitSelection(sc, "CAST_1.jpg", "CAST_2.jpg")

            // ▶ on the video → preview, plays, top line "<class> · <length>"
            SendHelpers.clickDesc("▶ CAST_60s.mp4")
            SendHelpers.waitUntil("video preview open", 10_000) { PhoneNav.screen(sc) is Screen.Preview }
            SendHelpers.waitUntil("preview video plays", 30_000) { PreviewProbe.videoPlaying }
            val line = By.text(java.util.regex.Pattern.compile("\\S+ · \\d+:\\d\\d"))
            SendHelpers.waitUntil("preview line '<class> · <length>' (M24)", 10_000) { d.hasObject(line) }
            Probe.record("preview_line", d.findObject(line)?.text)
            SendHelpers.settle()
            Shots.take("preview-video")
            d.pressBack()
            PhoneNav.waitScreen(sc, picker, "Back from the video preview → picker")
            SendHelpers.waitUntil("player released", 10_000) { !PreviewProbe.videoPlaying }
            PhoneNav.waitSelection(sc, "CAST_1.jpg", "CAST_2.jpg")

            // Long-press on a photo → preview (not picked); pinch zoom changes the scale
            SendHelpers.longClickDesc("CAST_3.jpg")
            SendHelpers.waitUntil("photo preview open", 10_000) { PhoneNav.screen(sc) is Screen.Preview }
            SendHelpers.settle()
            val before = PreviewProbe.photoScale
            val root = d.findObject(By.res("android", "content"))
            root.pinchOpen(0.8f, 1_000)
            SendHelpers.waitUntil("pinch zoom changed the scale", 5_000) { PreviewProbe.photoScale > before + 0.2f }
            Probe.record("preview_photo_scale", PreviewProbe.photoScale)
            SendHelpers.settle()
            Shots.take("preview-photo-zoomed")
            PhoneNav.tapTopBack { PhoneNav.screen(sc) == picker }
            PhoneNav.waitScreen(sc, picker, "top Back from the photo preview → picker")
            PhoneNav.waitSelection(sc, "CAST_1.jpg", "CAST_2.jpg")
            assertTrue("the long-press picked nothing", PhoneNav.selection(sc).none { it == "CAST_3.jpg" })
            PhoneNav.picker(sc).reset() // leave without the discard question for the next class
        }
    }
}
