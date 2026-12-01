package app.ferry

import app.ferry.core.upload.ItemMeta
import app.ferry.core.upload.ItemRow
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.Summary
import app.ferry.ui.common.TransferText
import app.ferry.ui.common.TransferText.Saved
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Finished-send wording (U3), Send anyway once (U4), shared row texts (M4); Ph14. */
class TransferTextTest {
    private fun row(st: ItemStatus, original: Boolean = true, meta: ItemMeta? = null) = ItemRow(1, "a.jpg", 10, original, st, meta)
    private val saved = ItemStatus.Saved("a.jpg", false)
    private val strings = File(RepoFiles.root, "android/app/src/main/res/values/strings.xml").readText()

    @Test fun savedTexts() {
        assertEquals(Saved.Plain, TransferText.saved(row(saved), saved))
        assertEquals(Saved.Plain, TransferText.saved(row(saved, meta = ItemMeta(original = true)), saved))
        assertEquals(Saved.WithoutLocation, TransferText.saved(row(saved, original = false), saved))
        val renamed = ItemStatus.Saved("a (1).jpg", true)
        assertEquals(Saved.Renamed, TransferText.saved(row(renamed), renamed))
        assertEquals(Saved.OriginalSent, TransferText.saved(row(saved, meta = ItemMeta(original = true, shared = true)), saved))
        assertEquals(Saved.AsShared, TransferText.saved(row(saved, meta = ItemMeta(original = false, shared = true)), saved))
        assertEquals(Saved.AsSharedNote, TransferText.saved(row(saved, meta = ItemMeta(shared = true, locationNote = true)), saved))
        assertEquals("not a photo/video", Saved.Plain, TransferText.saved(row(saved, meta = ItemMeta(media = false, shared = true)), saved))
    }

    @Test fun sendAnywayOnce() { // U4
        assertTrue(TransferText.offersSendAnyway(row(ItemStatus.AlreadyOnPc("a.jpg"))))
        assertFalse(TransferText.offersSendAnyway(row(ItemStatus.AlreadyOnPc("a.jpg", identical = true))))
        assertFalse(TransferText.offersSendAnyway(row(saved)))
    }

    @Test fun doneCounts() { // U3
        assertEquals(4 to 3, TransferText.doneCounts(Summary(4, 1, 3, 0, 0, 0, 0, null)))
    }

    @Test fun doneOnlyWhenNothingIsLeftOver() { // A7 (CO8)
        assertTrue(TransferText.allDone(Summary(4, 0, 3, 0, 0, 0, 0, null)))
        assertTrue("the user's own Cancel", TransferText.allDone(Summary(2, 0, 0, 0, 0, 0, 3, StopReason.Cancelled)))
        assertFalse("PC disk full", TransferText.allDone(Summary(0, 0, 0, 0, 0, 40, 0, StopReason.DiskFull(2L shl 30))))
        assertFalse("older PC", TransferText.allDone(Summary(0, 0, 0, 0, 0, 5, 0, StopReason.OldPc)))
        assertFalse("time limit", TransferText.allDone(Summary(3, 0, 0, 0, 0, 2, 0, StopReason.TimeLimit)))
        assertFalse("PC not found", TransferText.allDone(Summary(0, 0, 0, 0, 0, 2, 0, StopReason.PcNotFound)))
        assertFalse("failed files", TransferText.allDone(Summary(3, 0, 0, 0, 2, 0, 0, null)))
        assertTrue(strings.contains("Not all sent — %1\$d sent to %2\$s, %3\$d not sent"))
    }

    @Test fun wordingIsTheDesignText() {
        for (w in listOf(
            "Done — %1\$d sent to %2\$s", "· %1\$d already on the PC", ">Done<", "Identical copy already on the PC",
            "Original sent", "Sent as the sharing app gave it", "its location may have been removed. To keep locations, send from Ferry\\'s own picker.",
        )) assertTrue("strings.xml has \"$w\"", strings.contains(w))
    }
}
