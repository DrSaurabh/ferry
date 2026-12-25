package app.ferry.service

import app.ferry.AppGraph
import app.ferry.core.SystemClock
import app.ferry.core.device.DeviceKey
import app.ferry.core.net.FerryApi
import app.ferry.core.upload.EngineState
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.UploadEngine
import app.ferry.core.upload.UploadItem
import app.ferry.core.upload.UploadSource
import app.ferry.core.upload.UploadTarget
import app.ferry.log.SendEvents
import app.ferry.media.PreparedItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The process-wide upload queue (`AppGraph.transfers`, design §3.4): holds the current [UploadEngine] and publishes
 * its state as `AppGraph.transfer` for the Transfer screen, Home and the notifications. `TransferService` drives it.
 *
 * Ph5a (B44): the engine lives here, not inside the service instance, so the finished summary stays on the Transfer
 * screen and **Retry / Send anyway** (screen or Results notification) still find the rows after the service has
 * stopped. A new send while the engine is running is appended (one combined summary); a new send after it finished
 * starts a fresh engine.
 */
class Transfers(
    private val api: () -> FerryApi?,
    /** 2.3: finds the device of a run again, and no other. */
    private val rediscover: suspend (UploadTarget) -> FerryApi?,
    /** 2.3 (rule 0): the device a run started now is for; it stays that one, whatever is chosen later. */
    private val target: () -> UploadTarget,
    private val sourceFor: (PreparedItem) -> UploadSource,
    private val log: (String) -> Unit,
    /** 2.1 send events (L1): one per engine (batch); null in tests. */
    private val newSendEvents: () -> SendEvents? = { null },
    private val pcName: () -> String? = { null },
    /** Ph15 (M1, M5): the send queue file; null in tests that don't need it. */
    private val keeper: app.ferry.queue.QueueKeeper? = null,
    /** Ph15: a saved queue to merge into a fresh run (queue file read, as prepared items) + where it came from. */
    private val savedQueue: () -> Pair<String, List<PreparedItem>>? = { null },
    /** Ph15: `send.resume` (batch, left, src). */
    private val onResume: (batch: String, left: Int, src: String) -> Unit = { _, _, _ -> },
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<EngineState?>(null)
    val state: StateFlow<EngineState?> = _state
    private var engine: UploadEngine? = null
    private var follow: Job? = null
    private var events: SendEvents? = null
    private val ids = AtomicLong()
    private val tokens = AtomicLong()
    private val handOvers = ConcurrentHashMap<Long, List<PreparedItem>>()

    /**
     * Retry was asked for (Results notification) but this process has no queue any more: Ferry was closed in the
     * meantime [H16]. The Transfer screen then says so instead of doing nothing (audit O5). Cleared by the next send.
     */
    val retryLost = MutableStateFlow(false)

    /** There is a queue (running or finished) that Retry can act on. */
    val hasQueue: Boolean get() = synchronized(this) { engine != null }

    fun newId(): Long = ids.incrementAndGet()

    /** In-process hand-over of prepared items to the service [CP8] (no binder size limit). */
    fun handOver(items: List<PreparedItem>): Long {
        val t = tokens.incrementAndGet()
        handOvers[t] = items
        return t
    }

    fun take(token: Long): List<PreparedItem>? = handOvers.remove(token)

    /** Work in progress (checked without suspending, see `UploadEngine.isRunning`). */
    val busy: Boolean get() = synchronized(this) { engine?.isRunning == true || next.isNotEmpty() }

    /**
     * 2.3 (rule 0): files sent while a run for another PC is going (the PC was changed meanwhile): never into that run, they
     * start when it has ended. Ph49a makes the visible line of this.
     */
    private val next = ArrayDeque<Pair<UploadTarget, List<PreparedItem>>>()

    private fun startNext() = synchronized(this) {
        if (engine?.isRunning == true) return@synchronized
        next.removeFirstOrNull()?.let { (to, items) -> addLocked(items, "new_send", to) }
    }

    private fun sameDevice(a: DeviceKey, b: DeviceKey): Boolean =
        if (a.unknown || b.unknown) a.unknown && b.unknown else if (a.id != null && b.id != null) a.id == b.id else a.copy(id = null).fits(null, b.name)

    fun add(items: List<PreparedItem>) {
        if (items.isEmpty()) return
        synchronized(this) {
            val to = target()
            val e = engine
            val last = next.lastOrNull()
            when {
                last != null && sameDevice(last.first.key, to.key) -> next[next.size - 1] = last.first to last.second + items
                last != null || e != null && e.isRunning && !sameDevice(e.device, to.key) -> next.addLast(to to items)
                else -> addLocked(items, "new_send", to)
            }
        }
    }

    /**
     * Ph15 (M5): the saved send queue goes again ([src] `worker` | `tap` | `app`). While a run is going its items are
     * merged into it by [add] already; here only when nothing runs.
     */
    fun resume(src: String): Boolean = synchronized(this) {
        if (busy) return@synchronized false
        addLocked(emptyList(), src, target())
    }

    private fun addLocked(newItems: List<PreparedItem>, src: String, to: UploadTarget): Boolean {
        retryLost.value = false
        var e = engine
        var items = newItems
        if (e == null || !e.isRunning) {
            // A saved queue (handed over earlier) is sent first, in the same run (one combined summary).
            val saved = try {
                savedQueue()
            } catch (ex: Exception) {
                log("send queue: $ex")
                null
            }
            val batch = saved?.first ?: newItems.firstNotNullOfOrNull { it.meta?.batch?.substringBefore(';') } ?: "%04x".format((Math.random() * 65536).toInt())
            if (saved != null && saved.second.isNotEmpty()) {
                items = saved.second + newItems
                onResume(batch, saved.second.size, src)
            }
            if (items.isEmpty()) return false
            follow?.cancel()
            keeper?.newRun(batch)
            val k = keeper
            val fresh = UploadEngine(scope, api, { rediscover(to) }, SystemClock, log = log, onWaiting = { if (k != null) scope.launch { k.copyNow() } },
                event = { name, kv -> AppGraph.event(name, *kv) }, target = to)
            e = fresh
            engine = fresh
            val ev = newSendEvents()
            events = ev
            _state.value = fresh.state.value
            follow = scope.launch {
                fresh.state.collect {
                    _state.value = it
                    try {
                        k?.onState(it)
                    } catch (e: Exception) {
                        log("send queue: $e")
                    }
                    // Logging never stops the queue's state (Ph11b): an error here is only noted.
                    try {
                        ev?.onState(it)
                    } catch (e: Exception) {
                        log("send events: $e")
                    }
                    if (it.phase.ended) scope.launch { startNext() }
                }
            }
        }
        try {
            events?.added(items.size, items.sumOf { it.size }, pcName())
        } catch (e: Exception) {
            log("send events: $e")
        }
        keeper?.added(items.map { app.ferry.queue.QueueItems.of(it) })
        e.add(items.map { UploadItem(it.id, sourceFor(it), it.name, it.size, it.mtimeMs, it.original, skipPrecheck = it.unreadable, meta = it.meta, ref = it.ref, dest = it.dest) })
        return true
    }

    /** A7 (CS1): the rows the engine re-queues are put back into the send queue too (a hand-over then keeps them). */
    fun sendAnyway(ids: Collection<Long>) {
        synchronized(this) {
            val e = engine ?: return
            val wanted = ids.toHashSet()
            val rows = rowsNow(e).filter { it.id in wanted && it.status is ItemStatus.AlreadyOnPc }
            e.sendAnyway(ids)
            keeper?.rearm(rows.map { it.id }, rows.associate { it.id to it.status })
        }
    }

    /** 2.2 (M244(3)): refused-program rows go again, to the Ferry inbox (the engine checks them against it). */
    fun sendToInbox(ids: Collection<Long>) {
        synchronized(this) {
            val e = engine ?: return
            val wanted = ids.toHashSet()
            val rows = rowsNow(e).filter { it.id in wanted && it.status is ItemStatus.Failed }
            e.sendToInbox(ids)
            keeper?.rearm(rows.map { it.id }, rows.associate { it.id to it.status }, toInbox = true)
        }
    }

    fun retry() {
        synchronized(this) {
            val e = engine ?: return
            val rows = rowsNow(e).filter { it.status is ItemStatus.Failed || it.status is ItemStatus.NotSent }
            e.retry()
            keeper?.rearm(rows.map { it.id }, rows.associate { it.id to it.status })
        }
    }

    private fun rowsNow(e: UploadEngine) = e.state.value.items
    fun cancel() { synchronized(this) { engine?.cancel() } }
    fun stopForTimeLimit() { synchronized(this) { engine?.stopForTimeLimit() } }

    /** Ph15 (M5, M14): the rest waits in the send queue; the engine ends in `Phase.Queued`. */
    fun handOver() { synchronized(this) { engine?.handOver() } }

    /** Ph15: writes the send queue now (hand-over); false = nothing to keep. */
    fun saveQueue(): Boolean = keeper?.save() ?: false

    companion object {
        /** Files not finished yet (the interrupted-transfer marker [A8]). */
        fun remaining(s: EngineState?): Int = s?.items?.count {
            it.status is ItemStatus.Waiting || it.status is ItemStatus.Checking || it.status is ItemStatus.Sending
        } ?: 0
    }
}
