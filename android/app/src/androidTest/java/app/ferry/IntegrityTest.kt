package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.log.EventLog
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.media.MediaPick
import app.ferry.media.SendCoordinator
import app.ferry.media.SendRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.common.TransferWords
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph21c (S2, design §7.2, PO214): phone → PC sends are hash-verified end to end. Two CI PCs answer the next n good
 * trailers with `422 hash_mismatch` (`--test-flip-hash=<n>`, CI only, CP223/CP237): PC-I1 (n = 1) → the item is
 * sent once more and saved, `verify dir=up result=retry_ok`; PC-I2 (n = 2) → the row says "Couldn't send intact —
 * try again", `verify dir=up result=failed`, and the host check finds nothing in PC-I2's inbox.
 * The photo is `PICK_A1.jpg` (left by `PickerAcrossAlbumsTest`).
 */
@RunWith(AndroidJUnit4::class)
class IntegrityTest {
    private val ctx get() = Probe.context

    private class Sent(val status: ItemStatus, val textSeen: Boolean, val lines: List<String>)

    private fun sendTo(pc: String, shot: String): Sent {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(pc)
        val row = SendHelpers.findImage("PICK_A1.jpg")
        val before = AppGraph.events.lastSeq
        LaunchHelpers.launch(open = MainActivity.OPEN_TRANSFER).use {
            SendHelpers.waitConnected()
            // The other test's finished send may still be the published state (same process): wait for THIS one.
            val previous = AppGraph.transfers.state.value
            val p = runBlocking { SendCoordinator.prepare(ctx, SendRequest.Picks(listOf(MediaPick(row.id, false)))) }
            SendCoordinator.start(ctx, if (p.needsLocationChoice.isEmpty()) p else SendCoordinator.withoutLocation(p))
            SendHelpers.waitTransfer("send finished", 90_000) { it != null && it !== previous && it.phase == Phase.Finished }
            val st = AppGraph.transfers.state.value!!
            val item = st.items.single()
            val text = TransferWords(ctx.resources).row(item)
            Probe.record("${shot}_row", "${item.status} \"$text\"")
            val seen = runCatching { SendHelpers.waitText(text.take(20), 10_000) }
                .onFailure { Probe.record("${shot}_text_not_seen", it) }.isSuccess
            SendHelpers.settle()
            Shots.take(shot)
            val lines = AppGraph.events.snapshot()
                .filter { (EventLog.seqOf(it) ?: 0) > before && it.contains(" verify ") && it.contains("dir=up") }
            Probe.record("${shot}_verify_lines", lines)
            return Sent(item.status, seen, lines)
        }
    }

    @Test
    fun oneMismatchIsSentAgainAndSaved() {
        val sent = sendTo(Probe.arg("pcI1", "10.0.2.2:18772"), "integrity-retry-ok")
        assertTrue("saved after one retry: ${sent.status}", sent.status is ItemStatus.Saved)
        val lines = sent.lines
        assertTrue("mismatch logged: $lines", lines.any { it.contains("result=mismatch") })
        assertTrue("retry_ok logged: $lines", lines.any { it.contains("result=retry_ok") })
    }

    @Test
    fun twoMismatchesFailTheRowAndKeepNothing() {
        val sent = sendTo(Probe.arg("pcI2", "10.0.2.2:18773"), "integrity-failed")
        assertEquals(ItemStatus.Failed(FailReason.NotIntact), sent.status)
        assertEquals("Couldn't send intact — try again", ctx.getString(R.string.row_failed_intact))
        assertTrue("the row text is on screen", sent.textSeen)
        val lines = sent.lines
        assertEquals("two mismatches: $lines", 2, lines.count { it.contains("result=mismatch") })
        assertTrue("failed logged: $lines", lines.any { it.contains("result=failed") })
    }
}
