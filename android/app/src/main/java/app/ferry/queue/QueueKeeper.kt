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
    private val items = LinkedHashMap<Long, QueueItem>()
    private var batch = ""
    private var created = 0L
    private var lastPhase: Phase? = null

    /** A fresh engine run. */
    @Synchronized
    fun newRun(batchId: String) {
        items.clear()
        batch = batchId
        created = now()
        lastPhase = null
    }

    @Synchronized
    fun added(more: List<QueueItem>) {
        for (q in more) items[q.id] = q
        save()
    }

    /** Mirrors the engine: ended rows leave the queue (copy deleted when delivered); the run's end decides the file. */
    @Synchronized
    fun onState(s: EngineState) {
        var changed = false
        for (r in s.items) {
            val q = items[r.id] ?: continue
            val delivered = r.status is ItemStatus.Saved || r.status is ItemStatus.AlreadyOnPc
            val ended = delivered || r.status is ItemStatus.Failed || r.status is ItemStatus.Cancelled ||
                r.status is ItemStatus.Unreadable ||
                (r.status is ItemStatus.NotSent && (r.status as ItemStatus.NotSent).reason != StopReason.HandedOver)
            if (!ended) continue
            items.remove(r.id)
            if (delivered) store.deleteCopy(q)
            changed = true
        }
        val phase = s.phase
        if (phase != lastPhase) {
            lastPhase = phase
            when (phase) {
                Phase.Finished -> {
                    items.clear()
                    store.delete(if (s.summary?.stop == StopReason.Cancelled) "cancelled" else "send ended")
                    return
                }
                Phase.Queued -> changed = true
                else -> {}
            }
        }
        if (changed) save()
    }

    /** M1: the engine entered WaitingForPc: copy shared (`uri:`) items into `files/pending/`. */
    fun copyNow() {
        val snapshot = synchronized(this) { items.values.toList() to batch }
        if (snapshot.first.none { it.ref.startsWith(QueueItem.URI) && it.state == QueueItem.TODO }) return
        val copied = copier().copyAll(snapshot.second, snapshot.first)
        synchronized(this) {
            for (c in copied) if (items.containsKey(c.id)) items[c.id] = c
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
}
