package app.ferry.ui.common

import android.content.res.Resources
import app.ferry.R
import app.ferry.core.device.Device
import app.ferry.core.upload.EngineState
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.ItemRow
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.Summary

/** Numbers behind the transfer wording; pure Kotlin (TransferMathTest). */
object TransferMath {
    /** "Sending 5 of 20": the file being sent = finished files + 1, capped at the total. */
    fun position(items: List<ItemRow>): Pair<Int, Int> {
        val done = items.count {
            it.status !is ItemStatus.Waiting && it.status !is ItemStatus.Checking && it.status !is ItemStatus.Sending
        }
        return minOf(done + 1, items.size) to items.size
    }

    fun fraction(s: EngineState): Float =
        if (s.totalBytes <= 0) 0f else (s.sentBytes.toDouble() / s.totalBytes).toFloat().coerceIn(0f, 1f)

    fun percent(st: ItemStatus.Sending): Int =
        if (st.total <= 0) 0 else ((st.sent * 100) / st.total).toInt().coerceIn(0, 100)

    /** Failed + not sent: what Retry would re-queue. */
    fun retryable(s: Summary): Int = s.failed + s.notSent
}

/** Which text a row/the finished title gets (Ph14: U3, U4, M4); pure Kotlin (`TransferTextTest`). */
object TransferText {
    enum class Saved { Plain, Renamed, WithoutLocation, OriginalSent, AsShared, AsSharedNote }

    fun saved(row: ItemRow, st: ItemStatus.Saved): Saved {
        val m = row.meta
        return when {
            // 2.2 (B12): also when the phone found the tags removed or the PC's check says so (LocationLoss).
            app.ferry.core.upload.LocationLoss.lost(row.original, m) -> Saved.WithoutLocation
            st.renamed -> Saved.Renamed
            m != null && m.shared && m.original -> Saved.OriginalSent
            m != null && m.shared && m.locationNote -> Saved.AsSharedNote
            m != null && m.shared && m.media -> Saved.AsShared
            else -> Saved.Plain
        }
    }

    /** 2.2 (design §6.2, B242 → Ph22a): a saved row that lost its location is drawn in the warning colour. */
    fun warnsWithoutLocation(row: ItemRow): Boolean =
        (row.status as? ItemStatus.Saved)?.let { saved(row, it) } == Saved.WithoutLocation

    /** 2.2 (B12): the "Photos shared from other apps can lose their location" line. */
    fun sharedHint(s: Summary): Boolean = s.sharedWithoutLocation > 0

    /** U4: Send anyway is offered once per row; after it the row is final. */
    fun offersSendAnyway(row: ItemRow): Boolean = (row.status as? ItemStatus.AlreadyOnPc)?.identical == false

    /** U3: "Done — N sent to <PC>" counts saved files; "· M already on the PC" only when M > 0. */
    fun doneCounts(s: Summary): Pair<Int, Int> = s.saved to s.alreadyOnPc

    /** 2.3 (design §2.5): "12 of 40 sent": what is on the device now, of all files of the send. */
    fun arrived(s: Summary): Int = s.saved + s.alreadyOnPc
    fun all(s: Summary): Int = arrived(s) + s.failed + s.notSent + s.cancelled

    /**
     * A7 (CO8, V5): "Done" only when nothing is left over: no failed / not-sent file and no stop other than the
     * user's Cancel. Otherwise the title says "Not all sent" (disk full, older PC, time limit, failures).
     */
    fun allDone(s: Summary): Boolean =
        s.failed + s.notSent == 0 && (s.stop == null || s.stop == app.ferry.core.upload.StopReason.Cancelled)
}

/** All transfer wording (plan §4.12) for the Transfer screen, Home's card and the notifications. */
class TransferWords(private val r: Resources) {
    fun pcName(s: EngineState?): String = s?.pcName?.takeIf { it.isNotBlank() } ?: r.getString(R.string.your_pc)

    fun headline(s: EngineState): String = when (s.phase) {
        Phase.Idle -> r.getString(R.string.preparing)
        Phase.Checking -> r.getString(R.string.transfer_checking, pcName(s))
        Phase.Sending -> TransferMath.position(s.items).let { (n, total) -> r.getString(R.string.transfer_sending, n, total) }
        Phase.WaitingForPc -> r.getString(R.string.waiting_for_pc, pcName(s))
        Phase.Finished -> s.summary?.let { summary(it, pcName(s), s.deviceType) } ?: ""
        Phase.Queued -> r.getString(R.string.queued_title, pcName(s))
    }

    fun notificationTitle(s: EngineState): String =
        if (s.phase == Phase.Sending) {
            TransferMath.position(s.items).let { (n, total) -> r.getString(R.string.notif_sending, n, total, pcName(s)) }
        } else {
            headline(s)
        }

    /** "18.2 MB/s · about 1 min left" while sending, else "". */
    fun detail(s: EngineState): String {
        if (s.phase != Phase.Sending) return ""
        return listOfNotNull(Format.speed(s.speedBps.toDouble()).takeIf { it.isNotEmpty() }, Format.eta(s.etaSeconds))
            .joinToString(" · ")
    }

    /**
     * U3: "Done — 4 sent to Home-PC · 3 already on the PC" (screen title and notification); A7 (CO8): "Not all
     * sent — 4 sent to Home-PC, 2 not sent" when files are left over.
     */
    fun summary(s: Summary, pcName: String, deviceType: String = Device.PC): String {
        val (n, already) = TransferText.doneCounts(s)
        val title = if (TransferText.allDone(s)) r.getQuantityString(R.plurals.done_title, n, n, pcName)
        else r.getString(R.string.not_all_title, n, pcName, s.failed + s.notSent)
        val withAlready = if (already > 0) title + " " + r.getString(if (deviceType == Device.PC) R.string.done_already else R.string.done_already_there, already) else title
        // 2.2 (B12, design §6.2): "Done — 12 sent to Home-PC · 2 without location".
        return if (s.savedWithoutLocation > 0) withAlready + " " + r.getString(R.string.done_without_location, s.savedWithoutLocation)
        else withAlready
    }

    /**
     * The lines under the summary: the shared-photo hint (2.2 B12: only when ≥ 1 shared item went without its
     * location), failed (Retry), and why the queue stopped.
     */
    fun summaryExtras(s: Summary, pcName: String, deviceType: String = Device.PC): List<String> = listOfNotNull(
        if (TransferText.sharedHint(s)) r.getString(R.string.shared_location_hint) else null,
        // 2.3 Ph50 (H240): the files are whole, only their date isn't the one they had here
        if (s.savedWithoutDate > 0) r.getQuantityString(R.plurals.arrived_without_date, s.savedWithoutDate, s.savedWithoutDate) else null,
        stopLine(s, pcName, deviceType),
        if (TransferMath.retryable(s) > 0) r.getString(R.string.summary_failed, TransferMath.retryable(s)) else null,
    )

    private fun stopLine(s: Summary, pcName: String, deviceType: String): String? = when (val stop = s.stop) {
        is StopReason.DiskFull -> if (deviceType != Device.PC) r.getString(if (deviceType == Device.TV) R.string.device_full_tv else R.string.device_full, pcName) else stop.missingBytes?.takeIf { it > 0 }
            ?.let { r.getString(R.string.pc_disk_full_need, Format.size(it)) } ?: r.getString(R.string.pc_disk_full)
        StopReason.PcNotFound -> if (deviceType == Device.PC) r.getQuantityString(R.plurals.gave_up_waiting, s.notSent, pcName, s.notSent)
        else r.getString(R.string.device_gave_up, pcName, TransferText.arrived(s), TransferText.all(s))
        StopReason.Closed -> r.getString(R.string.device_gave_up_closed, pcName, TransferText.arrived(s), TransferText.all(s))
        StopReason.OldPc -> r.getString(R.string.status_old_pc)
        StopReason.TimeLimit -> r.getString(R.string.time_limit)
        StopReason.HandedOver -> r.getString(R.string.queued_line, pcName)
        StopReason.Cancelled, null -> null
    }

    /** 2.3 (design §2.5): [run] = the send of this row; a phone or TV is called by its name. */
    fun row(row: ItemRow, run: EngineState? = null): String =
        (if (run == null || run.deviceType == Device.PC) null else onDevice(row, pcName(run))) ?: row(row, row.status)

    private fun onDevice(row: ItemRow, name: String): String? {
        val st = row.status
        return when {
            st is ItemStatus.Saved && TransferText.saved(row, st).let { it != TransferText.Saved.WithoutLocation && it != TransferText.Saved.Renamed } ->
                r.getString(R.string.row_saved_on, name)
            st is ItemStatus.AlreadyOnPc -> r.getString(R.string.row_already_on, name)
            st is ItemStatus.NotSent && st.reason is StopReason.DiskFull -> r.getString(R.string.row_not_sent_device_full, name)
            st is ItemStatus.Failed && (st.reason == FailReason.PcError || st.reason == FailReason.BadRequest) -> r.getString(R.string.row_failed_device, name, st.detail ?: "500")
            st is ItemStatus.NotSent && (st.reason == StopReason.PcNotFound || st.reason == StopReason.Closed) -> r.getString(R.string.row_not_sent_device, name)
            else -> null
        }
    }

    private fun row(row: ItemRow, st: ItemStatus): String = when (st) {
        ItemStatus.Waiting -> r.getString(R.string.row_waiting)
        ItemStatus.Checking -> r.getString(R.string.row_checking)
        is ItemStatus.Sending -> r.getString(R.string.row_sending, TransferMath.percent(st))
        is ItemStatus.Saved -> when (TransferText.saved(row, st)) {
            TransferText.Saved.WithoutLocation -> r.getString(R.string.row_saved_no_location)
            TransferText.Saved.Renamed -> r.getString(R.string.row_saved_as, st.savedAs)
            TransferText.Saved.OriginalSent -> r.getString(R.string.row_original_sent)
            TransferText.Saved.AsShared -> r.getString(R.string.row_as_shared)
            TransferText.Saved.AsSharedNote -> r.getString(R.string.lose_location_note)
            TransferText.Saved.Plain -> r.getString(R.string.row_saved)
        }
        is ItemStatus.AlreadyOnPc -> r.getString(if (st.identical) R.string.row_identical else R.string.row_already)
        is ItemStatus.Failed -> when (st.reason) {
            FailReason.ConnectionKeptDropping -> r.getString(R.string.row_failed_drops)
            FailReason.FileChanged -> r.getString(R.string.row_failed_changed)
            FailReason.CantRead -> r.getString(R.string.row_failed_read)
            FailReason.CantReadOriginal -> r.getString(R.string.row_failed_location)
            FailReason.PcError -> r.getString(R.string.status_pc_error, st.detail ?: "500")
            FailReason.BadRequest -> r.getString(R.string.status_pc_error, st.detail ?: "400")
            FailReason.NotIntact -> r.getString(R.string.row_failed_intact)
            FailReason.BadDestination -> r.getString(R.string.row_failed_dest)
            // M244(3): the PC's own sentence when it sent one (same words), else ours.
            FailReason.NoAccess -> r.getString(R.string.row_failed_no_access)
            FailReason.TooBig -> r.getString(R.string.row_failed_too_big)
            FailReason.ProgramRefused -> st.detail ?: r.getString(R.string.row_failed_program)
        }
        ItemStatus.Cancelled -> r.getString(R.string.row_cancelled)
        ItemStatus.Unreadable ->
            if (row.meta?.shareAgain == true) r.getString(R.string.row_share_again) else r.getString(R.string.row_unreadable, row.name)
        is ItemStatus.NotSent -> when (st.reason) {
            StopReason.PcNotFound, StopReason.Closed -> r.getString(R.string.row_not_sent)
            is StopReason.DiskFull -> r.getString(R.string.row_not_sent_disk)
            StopReason.TimeLimit -> r.getString(R.string.row_not_sent_time)
            StopReason.OldPc -> r.getString(R.string.row_not_sent_old)
            StopReason.Cancelled -> r.getString(R.string.row_cancelled)
            StopReason.HandedOver -> r.getString(R.string.row_queued)
        }
    }
}
