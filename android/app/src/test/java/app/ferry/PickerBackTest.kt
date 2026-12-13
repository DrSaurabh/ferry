package app.ferry

import app.ferry.media.PickerBack
import app.ferry.media.PickerLogic
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Back in the picker. 2.2 (M233, adapted from the 2.1 B1/H59 "Discard N picks?" rule): selection mode first clears
 * the picks (with Undo), then an open album → All photos, then leave.
 */
class PickerBackTest {
    @Test fun selectionModeClearsFirst() {
        assertEquals(PickerBack.ClearPicks, PickerLogic.back(selecting = true, albumOpen = false))
        assertEquals(PickerBack.ClearPicks, PickerLogic.back(selecting = true, albumOpen = true))
    }

    @Test fun openAlbumGoesToAllPhotos() {
        assertEquals(PickerBack.CloseAlbum, PickerLogic.back(selecting = false, albumOpen = true))
    }

    @Test fun nothingPickedLeaves() {
        assertEquals(PickerBack.Leave, PickerLogic.back(selecting = false, albumOpen = false))
    }

    @Test fun backThreeTimesFromAnAlbumWithPicks() {
        var selecting = true
        var albumOpen = true
        val seen = ArrayList<PickerBack>()
        repeat(3) {
            val b = PickerLogic.back(selecting, albumOpen)
            seen.add(b)
            when (b) {
                PickerBack.ClearPicks -> selecting = false
                PickerBack.CloseAlbum -> albumOpen = false
                PickerBack.Leave -> Unit
            }
        }
        assertEquals(listOf(PickerBack.ClearPicks, PickerBack.CloseAlbum, PickerBack.Leave), seen)
    }
}
