package app.ferry

import app.ferry.core.upload.Phase
import app.ferry.service.TransferLockRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A7 (CO7, P14): wake and Wi-Fi locks only while bytes can move, not while a send waits for the PC. */
class TransferLockRuleTest {
    @Test fun locksOnlyWhileTransferring() {
        assertTrue(TransferLockRule.wantLocks(uploading = true, phase = Phase.Sending, downloading = false))
        assertTrue(TransferLockRule.wantLocks(uploading = true, phase = Phase.Checking, downloading = false))
        assertFalse(TransferLockRule.wantLocks(uploading = true, phase = Phase.WaitingForPc, downloading = false))
        assertTrue("a download still runs", TransferLockRule.wantLocks(uploading = true, phase = Phase.WaitingForPc, downloading = true))
        assertFalse("a download that waits for the PC (B7)", TransferLockRule.wantLocks(uploading = false, phase = null, downloading = true, downloadWaits = true))
        assertTrue("a send runs", TransferLockRule.wantLocks(uploading = true, phase = Phase.Sending, downloading = true, downloadWaits = true))
        assertFalse(TransferLockRule.wantLocks(uploading = false, phase = Phase.Finished, downloading = false))
    }

    /** R201: a short PC nap is waited out awake; only a long wait lets the phone sleep. */
    @Test
    fun aDownloadKeepsTheLocksForTheFirstTenMinutesOfAWait() {
        val t = 1_800_000_000_000L
        assertFalse("not waiting", TransferLockRule.longWait(0, t))
        assertFalse(TransferLockRule.longWait(t, t + 9 * 60_000L))
        assertTrue(TransferLockRule.longWait(t, t + 10 * 60_000L))
    }
}
