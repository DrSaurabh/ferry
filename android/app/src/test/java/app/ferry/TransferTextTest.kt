package app.ferry

import app.ferry.core.upload.Gps
import app.ferry.core.upload.ItemMeta
import app.ferry.core.upload.LocationLoss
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

/** Finished-send wording (U3), Send anyway once (U4), shared row texts (M4); Ph14. */
class TransferTextTest {
    private fun row(st: ItemStatus, original: Boolean = true, meta: ItemMeta? = null) = ItemRow(1, "a.jpg", 10, original, st, meta)
    private val saved = ItemStatus.Saved("a.jpg", false)
    private val strings = RepoFiles.strings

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
        // Ph22a (B242): only a saved row without location is drawn in the warning colour.
        org.junit.Assert.assertTrue(TransferText.warnsWithoutLocation(row(saved, original = false)))
        org.junit.Assert.assertFalse(TransferText.warnsWithoutLocation(row(saved)))
        org.junit.Assert.assertFalse(TransferText.warnsWithoutLocation(row(ItemStatus.Waiting, original = false)))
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

    @Test fun removedLocationSaysWithoutLocation() { // 2.2 (B11/B12, design §6.2)
        val removed = ItemMeta(gps = Gps.Removed, original = true, shared = true)
        assertEquals(Saved.WithoutLocation, TransferText.saved(row(saved, meta = removed), saved))
        assertEquals("even when renamed", Saved.WithoutLocation, TransferText.saved(row(ItemStatus.Saved("a (1).jpg", true), meta = removed), ItemStatus.Saved("a (1).jpg", true)))
        assertEquals("from Ferry's picker too", Saved.WithoutLocation, TransferText.saved(row(saved, meta = ItemMeta(gps = Gps.Removed, original = true)), saved))
        assertEquals("not a photo: no location to lose", Saved.Plain, TransferText.saved(row(saved, meta = ItemMeta(gps = Gps.Removed, media = false)), saved))
        assertEquals(Saved.OriginalSent, TransferText.saved(row(saved, meta = ItemMeta(gps = Gps.Yes, original = true, shared = true)), saved))
    }

    @Test fun pcAnswerIsTheSecondLineOfDefence() { // B12: the worse of both
        assertTrue(LocationLoss.pcSaysLost(Gps.Yes, "zeroed"))
        assertTrue(LocationLoss.pcSaysLost(Gps.Unknown, "zeroed"))
        assertTrue(LocationLoss.pcSaysLost(Gps.Yes, "no"))
        assertFalse("a photo that never had a location", LocationLoss.pcSaysLost(Gps.No, "no"))
        assertFalse(LocationLoss.pcSaysLost(Gps.Yes, "yes"))
        assertFalse("2.1 PC: no answer", LocationLoss.pcSaysLost(Gps.Yes, null))
        assertFalse("not a JPEG the PC can read", LocationLoss.pcSaysLost(Gps.Yes, "unknown"))
        assertTrue("sent without location by choice", LocationLoss.lost(false, null))
        assertFalse(LocationLoss.lost(true, null))
    }

    @Test fun sharedHintOnlyWhenASharedItemLostIt() {
        assertFalse(TransferText.sharedHint(Summary(3, 0, 0, 1, 0, 0, 0, null)))
        assertTrue(TransferText.sharedHint(Summary(3, 0, 0, 2, 0, 0, 0, null, sharedWithoutLocation = 1)))
    }

    @Test fun wordingIsTheDesignText() {
        for (w in listOf(
            "Done — %1\$d sent to %2\$s", "· %1\$d already on the PC", ">Done<", "Identical copy already on the PC",
            "Original sent", "Sent as the sharing app gave it", "its location may have been removed. To keep locations, send from Ferry\\'s own picker.",
            "· %1\$d without location", "Photos shared from other apps can lose their location. Send from Ferry to keep it.",
        )) assertTrue("strings.xml has \"$w\"", strings.contains(w))
    }

    /** 2.3 Ph50 (design §1.5, §2.5, H240): a phone or TV is called by its name, and nothing on it is called "the PC". */
    @Test fun wordingForPhonesAndTvs() {
        for (w in listOf(
            ">Send to<", "Photos go to its gallery, other files to Downloads", "Kept in Ferry on the TV", "Choose a folder on this PC…",
            "Phones show up here while Ferry is open on their screen.", "Send %1\$d to %2\$s",
            "%1\$s doesn\\'t answer any more. %2\$d of %3\$d sent. Open Ferry on it, then tap Retry.",
            "Ferry was closed on %1\$s. %2\$d of %3\$d sent. Open Ferry on it, then tap Retry.",
            "%1\$d files arrived without their file date.", "Saved on %1\$s", "· %1\$d already there",
        )) assertTrue("strings has \"$w\"", strings.contains(w))
    }
}
