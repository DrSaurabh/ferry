package app.ferry

import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.media.GridEntry
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.send.PreviewProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2 Ph24a (P21, B15, M236c; design §3.3, mockup `phone-preview`): the preview overlay pages across the grid's items
 * in grid order (swipe left = the next one), one player follows the page (a video plays, a photo page stops it), the
 * tick picks the shown item without leaving ("Send 1"), Back returns to the grid with the pick kept; with nothing
 * picked "Send" sends the shown item (PC-A). Uses CAST_60s.mp4 and the photos of earlier classes.
 */
@RunWith(AndroidJUnit4::class)
class PreviewOverlayTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val ctx get() = Probe.context

    @Test
    fun pagerTickAndSendThisItem() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            SendHelpers.waitConnected()
            val vm = PhoneNav.picker(sc)
            LaunchHelpers.waitFor("grid loaded", compose, 30_000) { vm.library.value.items.any { it.name == "CAST_60s.mp4" } && !vm.loading.value }
            val cells = vm.library.value.recent.filterIsInstance<GridEntry.Cell>().map { it.item }
            val v = cells.indexOfFirst { it.name == "CAST_60s.mp4" }
            assertTrue("a photo next to the video", v + 1 < cells.size && !cells[v + 1].isVideo)
            Probe.record("overlay_pages", cells.map { it.name })

            // The video's page: it plays.
            compose.onNodeWithContentDescription("CAST_60s.mp4").performTouchInput { click() }
            LaunchHelpers.waitFor("preview at the video", compose, 10_000) { PreviewProbe.open && PreviewProbe.page == v }
            LaunchHelpers.waitFor("the video plays", compose, 30_000) { PreviewProbe.videoPlaying }

            // Swipe left → the next item (a photo): the one player stops.
            compose.onNodeWithTag("preview").performTouchInput { swipeLeft() }
            LaunchHelpers.waitFor("next page", compose, 10_000) { PreviewProbe.page == v + 1 }
            LaunchHelpers.waitFor("player stopped on a photo page", compose, 10_000) { !PreviewProbe.videoPlaying }
            val photo = cells[v + 1]
            LaunchHelpers.waitForText(compose, " MB", 10_000) // photo info line "<w>×<h> · <size> · <day> <time>" (M236c)

            // The tick picks the shown photo without leaving; the button reads "Send 1".
            compose.onNodeWithTag("preview-tick").performClick()
            LaunchHelpers.waitFor("photo picked from the preview", compose, 5_000) { vm.selection.value == setOf(photo.id) }
            assertTrue("still open", PreviewProbe.open)
            LaunchHelpers.waitForText(compose, ctx.getString(R.string.picker_send_n, 1))
            assertTrue(SendHelpers.logged("pick op=add count=1 n=1 src=preview"))
            LaunchHelpers.settle(compose)
            Shots.take("send-preview-photo")

            // Back to the video page and Back out: the grid, pick kept, player released.
            compose.onNodeWithTag("preview").performTouchInput { swipeRight() }
            LaunchHelpers.waitFor("previous page", compose, 10_000) { PreviewProbe.page == v }
            SendHelpers.device.pressBack()
            LaunchHelpers.waitFor("overlay closed", compose, 10_000) { !PreviewProbe.open && !PreviewProbe.videoPlaying }
            assertEquals(setOf(photo.id), vm.selection.value)
            assertTrue(SendHelpers.logged("preview event=close index=$v"))

            // Nothing picked: "Send" in the preview sends the shown item.
            vm.clear("clear")
            LaunchHelpers.waitFor("cleared", compose, 5_000) { !app.ferry.ui.phone.send.SendProbe.selecting }
            compose.onNodeWithContentDescription(photo.name).performTouchInput { click() }
            LaunchHelpers.waitFor("preview at the photo", compose, 10_000) { PreviewProbe.open && PreviewProbe.page == v + 1 }
            compose.onNodeWithTag("preview-action").performClick()
            SendHelpers.waitTransfer("the shown photo sent", 90_000) { it?.phase == Phase.Finished && it.items.size == 1 }
            val s = AppGraph.transfers.state.value!!
            Probe.record("preview_sent", s.items.map { "${it.name}=${it.status}" })
            assertEquals(photo.name, s.items.single().name)
            assertTrue(s.items.single().status is ItemStatus.Saved || s.items.single().status is ItemStatus.AlreadyOnPc)
            assertEquals(Screen.Transfer, PhoneNav.screen(sc))
            // The overlay's state is gone with the send (design §3.2: a started send ends the picks and the preview).
            Probe.record("overlay_probe_after_send", PreviewProbe.open)
            Probe.record("overlay_log", AppGraph.ringLog.snapshot().filter { it.contains("tag=preview") || it.contains("screen name=") }.takeLast(12))
            assertEquals("the overlay closed with the send", null, vm.preview.value)
        }
    }
}
