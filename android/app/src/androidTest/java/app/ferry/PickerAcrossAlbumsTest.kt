package app.ferry

import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import app.ferry.core.upload.ItemStatus
import app.ferry.media.PickerMode
import app.ferry.ui.phone.send.PickerViewModel
import app.ferry.core.upload.Phase
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.common.MediaAccess
import app.ferry.ui.common.mediaAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite class 3 (plan §4.14) [P3] [A17]: six photos made by the shell in `DCIM/AlbumA` (PICK_A1–3) and
 * `Pictures/AlbumB` (PICK_B1–3). In the real picker: select A1, A2 in All photos (2.2: long-press, then tap), the
 * album chip → AlbumB → select B1, the chip → All photos again → the picker's selection is still [A1, A2, B1] (read
 * from its ViewModel, B57); Send 3 → the Transfer screen, all 3 saved on PC-A in library order (2.2 PickSet; was pick
 * order) (host check: exactly these 3 PICK_ names in the inbox). UiAutomator only (no Compose test rule, B50).
 */
@RunWith(AndroidJUnit4::class)
class PickerAcrossAlbumsTest {
    private val picked = listOf("PICK_A1.jpg", "PICK_A2.jpg", "PICK_B1.jpg") // 2.2: sent in library order (PickSet)
    private val ctx get() = Probe.context

    @Test
    fun selectionSurvivesAlbumAndTabSwitches() {
        LaunchHelpers.cleanPrefs(welcomeDone = true) // manual = PC-A
        assertEquals(MediaAccess.Full, mediaAccess(Probe.context))
        for (n in listOf("PICK_A1.jpg", "PICK_A2.jpg", "PICK_A3.jpg", "PICK_B1.jpg", "PICK_B2.jpg", "PICK_B3.jpg")) {
            SendHelpers.findImage(n)
        }
        recordBuckets()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected() // Ph23: the picker is the Send tab's root
            SendHelpers.pick("PICK_A1.jpg") // 2.2 (P21): long-press starts selection mode, then taps toggle
            SendHelpers.pick("PICK_A2.jpg")
            waitSelection(sc, "PICK_A1.jpg", "PICK_A2.jpg")
            SendHelpers.settle()
            Shots.take("picker-recent")

            // 2.2 (design §3.1): the album chip → the album list (was the Albums tab).
            val all = ctx.getString(R.string.picker_all_photos)
            SendHelpers.tap("$all ▾")
            SendHelpers.waitText("AlbumB")
            SendHelpers.settle()
            Shots.take("picker-albums")
            SendHelpers.tap("AlbumB")
            SendHelpers.pick("PICK_B1.jpg")
            waitSelection(sc, "PICK_A1.jpg", "PICK_A2.jpg", "PICK_B1.jpg")
            SendHelpers.waitText("Select all")
            SendHelpers.settle()
            Shots.take("picker-album-grid")

            SendHelpers.tap("AlbumB ▾") // album → All photos (Back in selection mode would clear the picks, M233)
            SendHelpers.waitText(all)
            SendHelpers.tap(all)
            SendHelpers.findDesc("PICK_A1.jpg")
            waitSelection(sc, "PICK_A1.jpg", "PICK_A2.jpg", "PICK_B1.jpg") // kept across the album switches
            SendHelpers.settle()
            Shots.take("picker-bottom-bar")
            val order = libraryOrder(sc, picked)

            PhoneNav.tapPickerSend() // Ph23: "Send" is also the tab's title and bar label
            SendHelpers.waitTransfer("picked files saved", 90_000) { it?.phase == Phase.Finished && it.items.size == 3 }
            val s = AppGraph.transfers.state.value!!
            Probe.record("picker_sent", s.items.map { "${it.name}=${it.status}" })
            assertEquals("sent in library order (2.2 PickSet, design §3.2)", order, s.items.map { it.name })
            assertTrue(s.items.all { it.status is ItemStatus.Saved })
            assertTrue(SendHelpers.doneTitle(), SendHelpers.doneTitle().startsWith("Done — 3 sent to ")) // U3 (Ph14)
            SendHelpers.waitText(SendHelpers.doneTitle())
            SendHelpers.settle()
            Shots.take("picker-sent-summary")
        }
    }

    /**
     * The picker's real selection (names, in pick order), read from its ViewModel in the activity's store (B57):
     * UiAutomator's view of the Compose text can lag (seen on main run 63: "3 selected" on screen, old text read).
     */
    private fun selection(sc: ActivityScenario<MainActivity>): List<String?> {
        var names: List<String?> = emptyList()
        sc.onActivity { a ->
            val vm = ViewModelProvider(a)["picker-${PickerMode.Send}", PickerViewModel::class.java]
            names = vm.selection.value.map { vm.library.value.byId[it]?.name }
        }
        return names
    }

    private fun waitSelection(sc: ActivityScenario<MainActivity>, vararg want: String) {
        try {
            // 2.2: the picks are in library order (PickSet), compared as a set; the send order is checked at the end.
            SendHelpers.waitUntil("selection ${want.toList()}", 15_000) { selection(sc).toSet() == want.toSet() && selection(sc).size == want.size }
        } finally {
            Probe.record("picker_selection", selection(sc))
        }
    }

    /** [names] in the picker's library order (newest first), the order PickSet sends them in. */
    private fun libraryOrder(sc: ActivityScenario<MainActivity>, names: List<String>): List<String> {
        var out: List<String> = emptyList()
        sc.onActivity { a ->
            val vm = ViewModelProvider(a)["picker-${PickerMode.Send}", PickerViewModel::class.java]
            out = vm.library.value.items.map { it.name }.filter { it in names }
        }
        Probe.record("picker_library_order", out)
        return out
    }

    /** Which albums MediaStore put the six photos in (evidence for the job log). */
    private fun recordBuckets() {
        Probe.context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, "bucket_display_name", MediaStore.MediaColumns.DATE_MODIFIED),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'PICK_%'", null, null,
        )?.use { c -> while (c.moveToNext()) Probe.record("pick_row", "${c.getString(0)} album=${c.getString(1)} date=${c.getLong(2)}") }
    }
}
