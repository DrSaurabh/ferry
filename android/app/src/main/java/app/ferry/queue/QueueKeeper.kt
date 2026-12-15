package app.ferry.queue

import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueuePc
import app.ferry.core.queue.SendQueue
import app.ferry.core.upload.EngineState
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.core.upload.StopReason

/**
 * Keeps `send-queue.json` in step with the running send (design §2.6, M1, M5): written at send start, after each
 * finished item and at the hand-over; deleted when the send finishes or is cancelled. One keeper per process
 * (`Transfers`); one queue (= one batch) per engine run.
 */
class QueueKeeper(
    private val store: SendQueueStore,
    private val copier: () -> PendingCopier,
    private val pc: () -> QueuePc,
    private val now: () -> Long,
    private val log: (String) -> Unit = {},
) {
    /** Rows still to send (written to the file). */
    private val items = LinkedHashMap<Long, QueueItem>()
    /** A7 (CS1): every row of this run, so Retry / Send anyway can put ended rows back ([rearm]). */
    private val all = LinkedHashMap<Long, QueueItem>()
    /** Rows put back by [rearm]: an older state that still shows them ended is ignored until they run again. */
    private val rearmed = HashMap<Long, app.ferry.core.upload.ItemStatus?>()
    /** A7 (CO14): after a finished run, the copies Retry / Send anyway still need (deleted at the next run). */
    private var kept: List<QueueItem> = emptyList()
    private var batch = ""
    private var created = 0L
    private var lastPhase: Phase? = null

    /** A fresh engine run: the copies the previous run kept for Retry / Send anyway are no longer reachable. */
    @Synchronized
    fun newRun(batchId: String) {
        for (k in kept) store.deleteCopy(k)
        kept = emptyList()
        items.clear()
        all.clear()
        rearmed.clear()
        batch = batchId
        created = now()
        lastPhase = null
    }

    @Synchronized
    fun added(more: List<QueueItem>) {
        for (q in more) {
            items[q.id] = q
            all[q.id] = q
        }
        save()
    }

    /**
     * A7 (CS1): Retry / Send anyway reset these rows in the engine: they are part of the queue again (a hand-over
     * then saves them) and their copies are no longer "kept" leftovers.
     */
    @Synchronized
    fun rearm(ids: Collection<Long>, before: Map<Long, ItemStatus> = emptyMap(), toInbox: Boolean = false) {
        var any = false
        for (id in ids) {
            // 2.2 (M244(3)): "Send to Ferry inbox instead" — a later hand-over sends the saved row to the inbox too.
            val q = all[id]?.let { if (toInbox) it.copy(dest = null).also { c -> all[id] = c } else it } ?: continue
            if (items.put(id, q) == null) any = true
            rearmed[id] = before[id]
        }
        if (!any) return
        kept = kept.filter { it.id !in ids }
        save()
    }

    /** Mirrors the engine: ended rows leave the queue (copy deleted when saved); the run's end decides the file. */
    @Synchronized
    fun onState(s: EngineState) {
        var changed = false
        for (r in s.items) {
            val q = items[r.id] ?: continue
            val ended = isEnded(r.status)
            if (r.id in rearmed) {
                // A state from before Retry / Send anyway still shows the old end (the same status object). A new
                // end object means the row ran again and ended again between two states (R2): handle it normally.
                val old = rearmed[r.id]
                if (!ended || (old != null && r.status !== old)) rearmed -= r.id
                if (!ended || r.status === old || old == null) continue
            }
            if (!ended) continue
            items.remove(r.id)
            // Only a saved row's copy goes now: an AlreadyOnPc row may still be sent anyway (CS1).
            if (r.status is ItemStatus.Saved) store.deleteCopy(q)
            changed = true
        }
        val phase = s.phase
        if (phase != lastPhase) {
            lastPhase = phase
            when (phase) {
                Phase.Finished -> {
                    val cancelled = s.summary?.stop == StopReason.Cancelled
                    // CO14 (M1): copies of rows that still offer Retry / Send anyway stay until the next run or Cancel.
                    kept = if (cancelled) emptyList() else s.items.filter { keepsCopy(it.status) }.mapNotNull { all[it.id] }.filter { it.isCopy }
                    items.clear()
                    rearmed.clear()
                    store.delete(if (cancelled) "cancelled" else "send ended", keep = kept.mapNotNull { it.copyPath }.toSet())
                    return
                }
                Phase.Queued -> changed = true
                else -> {}
            }
        }
        if (changed) {
            // CS10: the last row ended outside the run's end (e.g. just after a hand-over): no stale file is left.
            if (items.isEmpty()) store.clearFile("nothing left to send") else save()
        }
    }

    /** M1: the engine entered WaitingForPc: copy shared (`uri:`) items into `files/pending/`. */
    fun copyNow() {
        val snapshot = synchronized(this) { items.values.toList() to batch }
        if (snapshot.first.none { it.ref.startsWith(QueueItem.URI) && it.state == QueueItem.TODO }) return
        val copied = copier().copyAll(snapshot.second, snapshot.first)
        synchronized(this) {
            for (c in copied) {
                if (items.containsKey(c.id)) items[c.id] = c
                if (all.containsKey(c.id)) all[c.id] = c
            }
            log("copy step: ${copied.count { it.isCopy }} copied, ${copied.count { it.state == QueueItem.SHARE_AGAIN }} share again")
            save()
        }
    }

    /** Writes the queue now (hand-over); false when there is nothing to keep or the write failed. */
    @Synchronized
    fun save(): Boolean {
        if (items.isEmpty()) return false
        return store.write(SendQueue(createdMs = created, batch = batch, pc = pc(), items = items.values.toList()))
    }

    companion object {
        fun isEnded(st: ItemStatus): Boolean =
            st is ItemStatus.Saved || st is ItemStatus.AlreadyOnPc || st is ItemStatus.Failed || st is ItemStatus.Cancelled ||
                st is ItemStatus.Unreadable || (st is ItemStatus.NotSent && st.reason != StopReason.HandedOver)

        /** A finished row that still offers Retry (failed / not sent) or Send anyway (already on the PC, not final). */
        fun keepsCopy(st: ItemStatus): Boolean =
            st is ItemStatus.Failed || (st is ItemStatus.NotSent && st.reason != StopReason.Cancelled) ||
                (st is ItemStatus.AlreadyOnPc && !st.identical)
    }
}
