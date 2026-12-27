package app.ferry

import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.media.GridEntry
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.send.PreviewProbe
import app.ferry.ui.phone.send.SendProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2 Ph24a (P21, U1, M216, M233, B15; design §3.2): the Send tab's gestures with Compose touch input on the grid
 * (`down; advanceEventTime(longPressTimeout + 100); moveTo; up`, M216 — not UiAutomator swipes):
 * tap → preview overlay (bar hidden, nothing picked); long-press + drag → a range in grid order; a drag that
 * starts on a picked item unselects its range and items the finger leaves get their old state back; taps toggle in
 * selection mode; a day header's Select / Clear day; ✕ clears without a question; the grid's scroll position is
 * the same after the preview and after a tab switch (`firstVisibleItemIndex`). Uses the media of earlier classes.
 */
@RunWith(AndroidJUnit4::class)
class PickerGestureTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val made = mutableListOf<android.net.Uri>()

    @After fun tidy() = made.forEach { u -> runCatching { Probe.context.contentResolver.delete(u, null, null) } }

    private fun photo(i: Int) {
        val cr = Probe.context.contentResolver
        val u = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put("_display_name", "GRID_$i.jpg"); put("mime_type", "image/jpeg"); put("relative_path", "Pictures/Grid"); put("is_pending", 1)
        })!!.also { made += it }
        cr.openOutputStream(u)!!.use { Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        cr.update(u, ContentValues().apply { put("is_pending", 0) }, null, null)
    }

    @Test
    fun galleryGestures() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        // B577: a grid a little longer than the screen (21 items) lost its place after the preview; 16 fit and showed nothing.
        val there = listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).sumOf { u ->
            Probe.context.contentResolver.query(u, arrayOf(MediaStore.MediaColumns._ID), null, null, null)!!.use { it.count }
        }
        repeat((21 - there).coerceAtLeast(0)) { photo(it) }
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            val vm = PhoneNav.picker(sc)
            LaunchHelpers.waitFor("grid with 8 items", compose, 30_000) {
                LaunchHelpers.hasTag(compose, "grid-recent") && vm.library.value.items.size >= 8 && !vm.loading.value
            }
            val cells = vm.library.value.recent.filterIsInstance<GridEntry.Cell>().map { it.item }
            val ids = cells.map { it.id }
            Probe.record("gesture_cells", cells.take(8).map { it.name })
            fun names(s: Set<Long>) = s.mapNotNull { id -> cells.firstOrNull { it.id == id }?.name }
            fun sel() = vm.selection.value
            fun centre(i: Int): Offset {
                val grid = compose.onNodeWithTag("grid-recent").fetchSemanticsNode().boundsInRoot
                val c = compose.onNodeWithContentDescription(cells[i].name).fetchSemanticsNode().boundsInRoot
                return Offset(c.center.x - grid.left, c.center.y - grid.top)
            }
            fun drag(from: Int, vararg to: Int) {
                val start = centre(from)
                val ends = to.map { centre(it) }
                compose.onNodeWithTag("grid-recent").performTouchInput {
                    down(start)
                    advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
                    for (e in ends) {
                        moveTo(e)
                        advanceEventTime(100)
                    }
                    up()
                }
                compose.waitForIdle()
            }

            // Tap (not selecting) → the preview overlay at that item; the bar hides; nothing is picked (U1).
            compose.onNodeWithContentDescription(cells[1].name).performTouchInput { click() }
            LaunchHelpers.waitFor("preview open", compose, 10_000) { PreviewProbe.open }
            var bar = true
            sc.onActivity { bar = it.tabs!!.barVisible }
            assertFalse("bar hidden over the preview", bar)
            assertTrue("a tap picks nothing", sel().isEmpty())
            assertEquals(ids[1], vm.preview.value)
            SendHelpers.device.pressBack()
            LaunchHelpers.waitFor("preview closed", compose, 10_000) { !PreviewProbe.open }

            // Long-press + drag from cell 0 to cell 5 → cells 0..5 selected (headers skipped), selection mode on.
            drag(0, 2, 5)
            assertEquals(ids.subList(0, 6).toSet(), sel())
            assertEquals("library order", ids.subList(0, 6), sel().toList())
            assertTrue(SendHelpers.logged("select.mode state=on via=longpress"))
            assertTrue(SendHelpers.logged("pick op=range count=6 n=6 src=grid"))
            SendHelpers.settle()
            Shots.take("send-select-range")

            // A drag that starts on a picked item unselects; moving back gives the left items their state back.
            drag(0, 4, 1) // 0..4 out while at 4, back to 1: only 0 and 1 out
            assertEquals(ids.subList(2, 6).toSet(), sel())
            // A drag from an unpicked item adds (6..7); the earlier picks stay.
            drag(6, 7)
            assertEquals(ids.subList(2, 8).toSet(), sel())

            // Selection mode: a tap toggles (no preview).
            compose.onNodeWithContentDescription(cells[2].name).performTouchInput { click() }
            LaunchHelpers.waitFor("tap toggled cell 2 off", compose, 5_000) { ids[2] !in sel() }
            assertFalse("no preview in selection mode", PreviewProbe.open)
            Probe.record("gesture_picks", names(sel()))

            // ✕ clears without a question (design §3.2).
            compose.onNodeWithTag("picker-clear").performClick()
            LaunchHelpers.waitFor("✕ cleared", compose, 5_000) { sel().isEmpty() }
            assertTrue(SendHelpers.logged("select.mode state=off via=clear"))

            // A day header: Select picks the whole day (mode on), then "Clear day" clears it.
            val firstDay = vm.library.value.recent.first() as GridEntry.Header
            val dayIds = vm.library.value.recent.drop(1).takeWhile { it is GridEntry.Cell }.map { (it as GridEntry.Cell).item.id }
            compose.onNodeWithTag("day-" + firstDay.day).performClick()
            LaunchHelpers.waitFor("day selected", compose, 5_000) { sel() == dayIds.toSet() }
            assertTrue(SendHelpers.logged("select.mode state=on via=day"))
            compose.onNodeWithTag("day-" + firstDay.day).performClick()
            LaunchHelpers.waitFor("day cleared", compose, 5_000) { sel().isEmpty() }

            // B15: the grid keeps its place after the preview and after a tab switch.
            val entries = vm.library.value.recent.size
            compose.onNodeWithTag("grid-recent").performScrollToIndex((entries - 1).coerceAtLeast(0))
            compose.waitForIdle()
            val place = SendProbe.firstVisible to SendProbe.firstVisibleOffset
            Probe.record("grid_place", place)
            assertTrue("there is a place to keep: $place", place.first > 0 || place.second > 0)
            val visible = cells.last()
            compose.onNodeWithContentDescription(visible.name).performTouchInput { click() }
            LaunchHelpers.waitFor("preview of the last item", compose, 10_000) { PreviewProbe.open }
            SendHelpers.device.pressBack()
            LaunchHelpers.waitFor("preview closed again", compose, 10_000) { !PreviewProbe.open }
            compose.waitForIdle()
            assertEquals("place kept after the preview", place, SendProbe.firstVisible to SendProbe.firstVisibleOffset)
            PhoneNav.tapTab(sc, Tab.Pc)
            PhoneNav.tapTab(sc, Tab.Send)
            LaunchHelpers.waitFor("grid back", compose, 10_000) { LaunchHelpers.hasTag(compose, "grid-recent") }
            compose.waitForIdle()
            assertEquals("place kept after a tab switch", place.first, SendProbe.firstVisible)
            if (entries > 24) assertTrue("the grid had scrolled", place.first > 0)
            Probe.record("picker_gestures", "ok")
        }
    }
}
