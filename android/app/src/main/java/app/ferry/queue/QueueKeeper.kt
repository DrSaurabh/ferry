package app.ferry.queue

import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueuePc
import app.ferry.core.queue.SendQueue
import app.ferry.core.upload.EngineState
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.core.upload.StopReason

/**
 * Keeps one PC's queue file in step with the send it belongs to (design §2.6, M1, M5): written at send start, after each
 * finished item and at the hand-over; deleted when the send finishes or is cancelled.
 *
 * 2.3 (rule 0, design §1.7): **one keeper per run**, on the file of the run's PC, and it writes no other. It [holds] the file
 * from the start of the run to its end; afterwards the file may be another run's and is never touched again, unless Retry
 * begins anew ([rearm]). The copies that a finished run keeps for Retry are its own and go with its [done].
 */
class QueueKeeper(
    store: SendQueueStore,
    private val copier: () -> PendingCopier,
    private val pc: () -> QueuePc,
    private val now: () -> Long,
    private val log: (String) -> Unit = {},
) {
    /** The run's queue file; another one only by [moveTo]. */
    var store: SendQueueStore = store
        private set
    /** The file is this run's now. */
    private var holds = false
    /** Rows still to send (written to the file). */
    private val items = LinkedHashMap<Long, QueueItem>()
    /** A7 (CS1): every row of this run, so Retry / Send anyway can put ended rows back ([rearm]). */
    private val all = LinkedHashMap<Long, QueueItem>()
    /** Rows put back by [rearm]: an older state that still shows them ended is ignored until they run again. */
    private val rearmed = HashMap<Long, app.ferry.core.upload.ItemStatus?>()
    /** A7 (CO14): after a finished run, the copies Retry / Send anyway still need (deleted by [done]). */
    private var kept: List<QueueItem> = emptyList()
    /** Rows whose copy nobody needs any more: a copy that is being made just now goes at once. */
    private val gone = HashSet<Long>()
    private val copying = Any()
    private var batch = ""
    private var created = 0L
    private var lastPhase: Phase? = null

    /** The run begins; [createdMs]: it goes on with a queue that has been waiting since then. */
    @Synchronized
    fun newRun(batchId: String, createdMs: Long? = null) {
        holds = true
        batch = batchId
        created = createdMs ?: now()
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

    /** What is still to be sent = what the file says. */
    @Synchronized fun current(): List<QueueItem> = items.values.toList()

    /**
     * A7 (CS1): Retry / Send anyway reset these rows in the engine: they are part of the queue again (a hand-over
     * then saves them) and their copies are no longer "kept" leftovers.
     */
    @Synchronized
    fun rearm(ids: Collection<Long>, before: Map<Long, ItemStatus> = emptyMap(), toInbox: Boolean = false) {
        holds = true
        lastPhase = null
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

    /** These rows go on in another run to the same PC, with their copies: this one has nothing to do with them any more. */
    @Synchronized
    fun giveUp(ids: Collection<Long>): List<QueueItem> {
        val out = ids.mapNotNull { all.remove(it) }
        items.keys.removeAll(ids.toSet())
        rearmed.keys.removeAll(ids.toSet())
        kept = kept.filter { it.id !in ids }
        return out
    }

    /**
     * The PC has told its id (or its name): the queue moves to the file of that key, together with [more], which was waiting
     * there. The new file is written and read back before the old one goes. False = everything stays as it was.
     */
    @Synchronized
    fun moveTo(to: SendQueueStore, more: List<QueueItem>): Boolean {
        val old = store
        if (!holds) return false
        for (q in more) {
            items[q.id] = q
            all[q.id] = q
        }
        store = to
        if (items.isEmpty()) return true
        if (save() && to.read()?.items == items.values.toList()) {
            old.clearFile("moved to ${to.file.name}")
            old.release()
            return true
        }
        log("queue not moved to ${to.file.name}")
        store = old
        for (q in more) {
            items -= q.id
            all -= q.id
        }
        return false
    }

    /** Mirrors the engine: ended rows leave the queue (copy deleted when saved); the run's end decides the file. */
    @Synchronized
    fun onState(s: EngineState) {
        if (!holds) return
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
            if (r.status is ItemStatus.Saved) {
                store.deleteCopy(q)
                gone += r.id
            }
            changed = true
        }
        val phase = s.phase
        if (phase.ended && rearmed.isNotEmpty()) return // the end of the run before Retry, seen late
        if (phase != lastPhase) {
            lastPhase = phase
            when (phase) {
                Phase.Finished -> {
                    finished(s)
                    return
                }
                Phase.Queued -> {
                    kept = s.items.filter { keepsCopy(it.status) && it.id !in items }.mapNotNull { all[it.id] }.filter { it.isCopy }
                    if (items.isEmpty()) store.clearFile("nothing left to send") else save()
                    release()
                    return
                }
                else -> {}
            }
        }
        if (changed) {
            // CS10: the last row ended outside the run's end (e.g. just after a hand-over): no stale file is left.
            if (items.isEmpty()) store.clearFile("nothing left to send") else save()
        }
    }

    private fun finished(s: EngineState) {
        val cancelled = s.summary?.stop == StopReason.Cancelled
        // CO14 (M1): copies of rows that still offer Retry / Send anyway stay until Done or Cancel.
        kept = if (cancelled) emptyList() else s.items.filter { keepsCopy(it.status) }.mapNotNull { all[it.id] }.filter { it.isCopy }
        rearmed.clear()
        val seen = s.items.mapTo(HashSet()) { it.id }
        items.keys.removeAll(seen)
        gone += seen - kept.map { it.id }.toSet()
        if (items.isNotEmpty()) { // joined just as the run ended: the engine goes on with them
            lastPhase = null
            save()
            return
        }
        store.delete(if (cancelled) "cancelled" else "send ended", keep = kept.mapNotNull { it.copyPath }.toSet())
        holds = false
    }

    /**
     * The run ends here, its file waits on (hand-over, or Ferry's service was stopped while the run was in line). It is
     * still this keeper's (a copy step may be going on) until another run takes it, which empties this one ([giveUp]).
     */
    @Synchronized
    fun release() {
        if (!holds) return
        holds = false
        store.release()
    }

    /** Cancel on a run in line: its file and copies go; [keepFor] = rows that go back to the finished run with their copies. */
    @Synchronized
    fun cancelLine(keepFor: Collection<Long> = emptyList()) {
        kept = kept + keepFor.mapNotNull { all[it] }.filter { k -> k.isCopy && kept.none { it.id == k.id } }
        gone += items.keys - kept.map { it.id }.toSet()
        items.clear()
        rearmed.clear()
        if (holds) store.delete("cancelled", keep = kept.mapNotNull { it.copyPath }.toSet())
        holds = false
    }

    /** Done was tapped: the copies kept for Retry / Send anyway go. What still waits in the file stays. */
    @Synchronized
    fun done() {
        for (k in kept) store.deleteCopy(k)
        gone += all.keys - items.keys
        kept = emptyList()
    }

    /** M1: the engine entered WaitingForPc, or the run waits in line: copy shared (`uri:`) items into `files/pending/`. */
    fun copyNow(): Unit = synchronized(copying) {
        val snapshot = synchronized(this) { items.values.toList() to batch }
        if (snapshot.first.none { it.ref.startsWith(QueueItem.URI) && it.state == QueueItem.TODO }) return
        val copied = copier().copyAll(snapshot.second, snapshot.first)
        synchronized(this) {
            for (c in copied) {
                if (items.containsKey(c.id)) items[c.id] = c
                if (all.containsKey(c.id)) all[c.id] = c
                kept = kept.map { if (it.id == c.id) c else it }
                val new = c.isCopy && snapshot.first.none { it.ref == c.ref }
                if (new && (c.id in gone || c.id !in all)) store.deleteCopy(c)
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
