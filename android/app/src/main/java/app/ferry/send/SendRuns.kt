package app.ferry.send

import app.ferry.core.Clock
import app.ferry.core.Limits23
import app.ferry.core.SystemClock
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.DeviceName
import app.ferry.core.fs.FsLoc
import app.ferry.core.net.FerryApi
import app.ferry.core.queue.QueueFiles
import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueuePc
import app.ferry.core.queue.SendQueue
import app.ferry.core.upload.EngineConfig
import app.ferry.core.upload.EngineState
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.ItemRow
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.Summary
import app.ferry.core.upload.UploadEngine
import app.ferry.core.upload.UploadItem
import app.ferry.core.upload.UploadTarget
import app.ferry.log.SendEvents
import app.ferry.media.PreparedItem
import app.ferry.queue.QueueKeeper
import app.ferry.queue.SendQueueStore
import app.ferry.queue.SendQueues
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** One file of a run: what the engine sends, and what a PC's queue file says of it. */
class RunItem(val upload: UploadItem, val queue: QueueItem) {
    val id: Long get() = upload.id
}

enum class RunState { Running, InLine, Parked, Finished }

/** What the screens see of one send. [files] = still to go while it isn't running; [ended] = when it ended, 1, 2, 3 …; 0 = never. */
data class Run(
    val id: Long,
    val target: UploadTarget,
    val dest: FsLoc?,
    val state: RunState,
    val engine: EngineState?,
    val files: Int = 0,
    val ended: Long = 0,
    /** The queue file ([QueueFiles.fileKey]) that is this run's at the moment: no waiting banner for it. */
    val queue: String? = null,
)

/**
 * 2.3 (rule 0, design §1.7): every send of this process, **each bound to the device it was started for**. One engine per run, at
 * most one runs; the others stand in line and start by themselves. Nothing in here knows which PC is chosen at the moment.
 *
 * - Files for the device of a run that is running or in line join it; for any other device they are a run of their own.
 * - A run in line for a PC **is** that PC's queue file: written at once, started from it, merged with it only when it is made.
 * - A running send that only waits for its PC goes to that PC's queue as soon as something else is in line. A phone or TV that is
 *   silent for a minute goes to the end of the line; the engine ends it after 10 minutes of silence, counted in all.
 * - A finished run stays for Retry / Send anyway until [done]; with it go the copies kept for them.
 * - A key that is only a name becomes the PC's id at its first answer (the engine): run and file move together, and what waits
 *   for that id already joins, each file once.
 *
 * The service drives it (`TransferService`); all state is behind one lock, nothing suspends under it.
 */
class SendRuns(
    /** Where the device of a run is now, if the app knows; the engine asks who answers there before it sends anything. */
    private val api: (UploadTarget) -> FerryApi?,
    /** Finds the device of a run again, and no other. */
    private val rediscover: suspend (UploadTarget) -> FerryApi?,
    private val queues: SendQueues,
    private val newKeeper: (SendQueueStore, () -> QueuePc) -> QueueKeeper,
    private val prepare: (PreparedItem) -> RunItem,
    /** A queue file's items, ready to be sent, with the ids that the second argument gives. */
    private val load: (SendQueue, (QueueItem) -> Long) -> List<RunItem>,
    private val log: (String) -> Unit,
    /** Catalogue event lines; the app passes `AppGraph.event`. */
    private val event: (String, Array<out Pair<String, Any?>>) -> Unit = { _, _ -> },
    /** 2.1 send events (L1): one per engine (batch); null in tests. */
    private val newSendEvents: () -> SendEvents? = { null },
    /** `send.resume` (batch, left, src). */
    private val onResume: (batch: String, left: Int, src: String) -> Unit = { _, _, _ -> },
    /** A queue waits from now on (file key): the app arms the periodic check. */
    private val onQueued: (String) -> Unit = {},
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: Clock = SystemClock,
    private val config: EngineConfig = EngineConfig(),
) {
    private inner class Slot(val id: Long, var target: UploadTarget, val dest: FsLoc?, val src: String) {
        var state = RunState.InLine
        /** Null until its first start; of a phone's or TV's run that never started, [still] says how it ended. */
        var engine: UploadEngine? = null
        var still: EngineState? = null
        var events: SendEvents? = null
        var follow: Job? = null
        /** PCs only. */
        var keeper: QueueKeeper? = null
        val items = LinkedHashMap<Long, RunItem>()
        /** Already handed to the engine. */
        val given = HashSet<Long>()
        /** Rows that go on in another run to the same device. */
        val moved = HashSet<Long>()
        /** Retry or Send anyway, waiting for its turn, and the rows it is for. */
        var redo: ((UploadEngine) -> Unit)? = null
        var redoRows: Set<Long> = emptySet()
        /** Items taken from the queue file when the run was made. */
        var resumed = 0
        var batch = ""
        var waited = false
        /** Cancel was tapped, the engine is ending: files sent now are a run of their own. */
        var cancelled = false
        /** Since when the device has been silent in this turn; 0 = it isn't. */
        var silentSince = -1L
        var ended = 0L

        val key: DeviceKey get() = engine?.device ?: target.key
        val active: Boolean get() = state != RunState.Finished

        fun files(): Int = when {
            engine != null && state == RunState.InLine -> keeper?.current()?.size ?: redoRows.size + items.keys.count { it !in given }
            engine != null -> remaining(engine?.state?.value)
            else -> keeper?.current()?.size ?: items.size
        }

        fun shown(): EngineState? = (engine?.state?.value ?: still)?.let { if (moved.isEmpty()) it else without(it, moved) }
    }

    /** In the order of the line; finished ones stand anywhere. */
    private val slots = ArrayList<Slot>()
    /** Keepers of files that wait after their run has ended (a copy step may still be going on). */
    private val left = HashMap<String, QueueKeeper>()
    private val runIds = AtomicLong()
    private val ids = AtomicLong()
    private var endings = 0L
    private var timer: Job? = null
    /** The run that [handOver] stopped last, for [saveQueue]. */
    private var handed: Slot? = null

    private val _runs = MutableStateFlow<List<Run>>(emptyList())
    val runs: StateFlow<List<Run>> = _runs
    private val _state = MutableStateFlow<EngineState?>(null)

    /** The run in front ([front]): the one that is running, else the one that ended last. */
    val state: StateFlow<EngineState?> = _state

    /**
     * Retry was asked for (Results notification) but this process has no such run any more: Ferry was closed in the
     * meantime [H16]. The Transfer screen then says so instead of doing nothing (audit O5). Cleared by the next send.
     */
    val retryLost = MutableStateFlow(false)

    /** There is a run (running or finished) that Retry can act on. */
    val hasQueue: Boolean get() = synchronized(this) { slots.isNotEmpty() }

    /** Work in progress or in line (checked without suspending, see `UploadEngine.isRunning`). */
    val busy: Boolean get() = synchronized(this) {
        if (settle()) publish()
        slots.any { it.active }
    }

    fun newId(): Long = ids.incrementAndGet()

    // ------------------------------------------------------------------ hand-over to the service [CP8]

    /** What was tapped: the files, and the device and folder they are for. */
    class Handed(val items: List<PreparedItem>, val target: UploadTarget, val dest: FsLoc?)

    private val tokens = AtomicLong()
    private val hands = ConcurrentHashMap<Long, Handed>()

    /** In-process hand-over of prepared items to the service [CP8] (no binder size limit). */
    fun handOver(items: List<PreparedItem>, target: UploadTarget, dest: FsLoc?): Long {
        val t = tokens.incrementAndGet()
        hands[t] = Handed(items, target, dest)
        return t
    }

    fun take(token: Long): Handed? = hands.remove(token)

    // ------------------------------------------------------------------ calls

    /** Send was tapped: [target] is fixed from here on. Every item says itself which folder it goes to; [dest] is for the screens. */
    fun add(items: List<PreparedItem>, target: UploadTarget, dest: FsLoc? = null): Long = addItems(items.map(prepare), target, dest)

    fun addItems(items: List<RunItem>, target: UploadTarget, dest: FsLoc? = null): Long = synchronized(this) {
        if (items.isEmpty()) return@synchronized 0L
        retryLost.value = false
        settle()
        val same = slots.firstOrNull { it.active && !it.cancelled && same(it.key, target.key) }
        val s = same ?: Slot(runIds.incrementAndGet(), target, dest, "new_send").also { n ->
            if (target.handsOver) hold(n, queues.store(target.key), items.firstNotNullOfOrNull { it.upload.meta?.batch?.substringBefore(';') })
            slots += n
        }
        join(s, items)
        next()
        s.id
    }

    /**
     * The saved queue of [key] goes again ([src] `worker` | `tap` | `app`). False while the line isn't empty: then only the line
     * starts runs, and the queue waits on.
     */
    fun resumeQueue(key: DeviceKey, src: String): Boolean = resumeQueues(listOf(QueueFiles.fileKey(key)), src)

    /** The same for several PCs that are there (file keys): one after the other. */
    fun resumeQueues(files: List<String>, src: String): Boolean = synchronized(this) {
        settle()
        if (slots.any { it.active }) return@synchronized false
        var any = false
        for (f in files.distinct()) {
            val store = queues.store(f)
            val q = store.read()?.takeIf { it.items.isNotEmpty() } ?: continue
            val s = Slot(runIds.incrementAndGet(), UploadTarget.of(QueueFiles.device(q), Device.PC), q.items.first().dest, src)
            hold(s, store, null)
            slots += s
            any = true
        }
        if (any) retryLost.value = false
        next()
        any
    }

    /** [runId] 0 = the run that ended last (the notification of an older Ferry). False = there is no such run. */
    fun retry(runId: Long = 0): Boolean = synchronized(this) {
        settle()
        val s = find(runId) ?: return@synchronized false
        again(s, rows(s) { it.status is ItemStatus.Failed || it.status is ItemStatus.NotSent }) { it.retry() }
        true
    }

    /** A7 (CS1): the rows the engine re-queues are put back into the send queue too (a hand-over then keeps them). */
    fun sendAnyway(runId: Long, ids: Collection<Long>): Unit = synchronized(this) {
        settle()
        val s = find(runId) ?: return
        val wanted = ids.toHashSet()
        again(s, rows(s) { it.id in wanted && (it.status as? ItemStatus.AlreadyOnPc)?.identical == false }, unchecked = true) { it.sendAnyway(ids) }
    }

    /** 2.2 (M244(3)): refused-program rows go again, to the Ferry inbox (the engine checks them against it). */
    fun sendToInbox(runId: Long, ids: Collection<Long>): Unit = synchronized(this) {
        settle()
        val s = find(runId) ?: return
        val wanted = ids.toHashSet()
        again(s, rows(s) { it.id in wanted && (it.status as? ItemStatus.Failed)?.reason == FailReason.ProgramRefused }, toInbox = true) { it.sendToInbox(ids) }
    }

    /** Ends this one run and no other; [runId] 0 = the running one. One in line goes with its file and copies. */
    fun cancel(runId: Long = 0): Unit = synchronized(this) {
        settle()
        val s = (if (runId == 0L) slots.firstOrNull { it.state == RunState.Running } else slots.firstOrNull { it.id == runId && it.active }) ?: return
        cancelLocked(s)
        next()
    }

    /** The waiting banner's Cancel: the queue of [key], its copies, and nothing of another PC. */
    fun cancelQueue(key: DeviceKey) = cancelQueue(QueueFiles.fileKey(key))

    fun cancelQueue(file: String): Unit = synchronized(this) {
        settle()
        val s = slots.firstOrNull { it.active && !it.cancelled && fileOf(it) == file }
        if (s != null) cancelLocked(s) else {
            takeLeft(file)
            queues.store(file).delete("cancelled")
        }
        next()
    }

    /** Done was tapped: the run and the copies kept for its Retry go. What waits in its PC's queue waits on. */
    fun done(runId: Long): Unit = synchronized(this) {
        settle()
        val s = slots.firstOrNull { it.id == runId && !it.active } ?: return
        drop(s)
        publish()
    }

    /** 2.3 Ph52: what each row of a run was read from (`media:…`, `copy:…`, `uri:…`). Empty: no such run. */
    fun refs(runId: Long): Map<Long, String> = synchronized(this) { slots.firstOrNull { it.id == runId }?.items?.mapValues { it.value.queue.ref }.orEmpty() }

    /** dataSync time limit [A6]: the running one ends "Not sent". */
    fun stopForTimeLimit(): Unit = synchronized(this) {
        slots.firstOrNull { it.state == RunState.Running }?.engine?.stopForTimeLimit()
    }

    /** Ph15 (M5, M14): the rest of the running send waits in its PC's queue. A phone or TV has none: nothing happens. */
    fun handOver(): Unit = synchronized(this) {
        handed = slots.firstOrNull { it.state == RunState.Running && it.target.handsOver }
        handed?.engine?.handOver()
    }

    /** After [handOver]: writes that queue now; false = nothing to keep. */
    fun saveQueue(): Boolean = synchronized(this) { handed?.keeper?.save() ?: false }

    /**
     * The service has to stop (time limit, stopped by the user): nothing in line may start any more. A PC's files wait on in its
     * queue; a phone's or TV's end "Not sent", with Retry.
     */
    fun endLine(): Unit = synchronized(this) {
        settle()
        for (s in slots.filter { it.active && it.state != RunState.Running }) {
            val k = s.keeper
            when {
                s.state == RunState.Parked -> s.engine?.stopForTimeLimit()
                k != null -> {
                    leave(k)
                    if (s.engine == null) slots.remove(s) else stopWaiting(s)
                }
                else -> {
                    if (s.engine == null) s.still = notSent(s)
                    stopWaiting(s)
                }
            }
        }
        publish()
    }

    // ------------------------------------------------------------------ the line (all under the lock)

    private fun same(a: DeviceKey, b: DeviceKey): Boolean = when {
        a.id != null && b.id != null -> a.id == b.id
        // one is only a name: another PC may have that name, so they are not mixed until the name has become an id
        a.id != null || b.id != null -> false
        else -> DeviceName.clean(a.name) == DeviceName.clean(b.name)
    }

    private fun find(runId: Long): Slot? =
        if (runId != 0L) slots.firstOrNull { it.id == runId }
        else slots.firstOrNull { it.state == RunState.Running } ?: slots.filter { !it.active }.maxByOrNull { it.ended }

    private fun rows(s: Slot, which: (ItemRow) -> Boolean): List<ItemRow> =
        (s.engine?.state?.value ?: s.still)?.items?.filter { it.id !in s.moved && which(it) }.orEmpty()

    private fun fileOf(s: Slot): String? = s.keeper?.store?.file?.name?.let(QueueFiles::keyOfFile)

    /** The run takes the queue file of its PC; what waits in it goes along, once. */
    private fun hold(s: Slot, store: SendQueueStore, batch: String?) {
        val saved = store.read()?.takeIf { it.items.isNotEmpty() }
        val k = newKeeper(store) { s.key.let { QueuePc(id = it.id, name = it.name) } }
        s.keeper = k
        s.batch = saved?.batch ?: batch ?: "%04x".format((Math.random() * 65536).toInt())
        k.newRun(s.batch, saved?.createdMs)
        adopt(s, k, saved)
    }

    private fun adopt(s: Slot, k: QueueKeeper, saved: SendQueue?) {
        if (saved == null) return
        QueueFiles.keyOfFile(k.store.file.name)?.let(::takeLeft)
        val more = load(saved) { newId() }
        s.resumed += more.size
        for (i in more) s.items[i.id] = i
        k.added(more.map { it.queue })
    }

    /** The file is another run's or nobody's from now on: the ended run it came from keeps only its other rows. */
    private fun takeLeft(file: String) {
        val k = left.remove(file) ?: return
        val ids = k.current().map { it.id }
        k.giveUp(ids)
        val s = slots.firstOrNull { it.keeper === k } ?: return
        s.moved += ids
        if (rows(s) { true }.isEmpty()) drop(s)
    }

    private fun leave(k: QueueKeeper) {
        k.release()
        val file = QueueFiles.keyOfFile(k.store.file.name) ?: return
        if (k.current().isEmpty()) return
        left[file] = k
        onQueued(file)
    }

    private fun drop(s: Slot) {
        s.follow?.cancel()
        s.keeper?.done()
        slots.remove(s)
    }

    private fun join(s: Slot, more: List<RunItem>) {
        for (i in more) s.items[i.id] = i
        s.keeper?.added(more.map { it.queue })
        if (s.state != RunState.InLine) give(s)
        if (s.state == RunState.InLine && s.waited || s.engine?.state?.value?.phase == Phase.WaitingForPc) copy(s)
    }

    /** Shared files are copied while they wait: the right to read them ends with Ferry's process (M1). */
    private fun copy(s: Slot) {
        val k = s.keeper ?: return
        scope.launch { k.copyNow() }
    }

    /** Retry, Send anyway, Send to inbox: always to the device of [s]. */
    private fun again(s: Slot, rows: List<ItemRow>, toInbox: Boolean = false, unchecked: Boolean = false, act: (UploadEngine) -> Unit) {
        if (rows.isEmpty()) return
        retryLost.value = false
        val ids = rows.map { it.id }
        val before = rows.associate { it.id to it.status }
        val k = s.keeper
        if (s.state == RunState.Running) {
            k?.rearm(ids, before, toInbox)
            s.engine?.let(act)
            return publish()
        }
        if (s.active) return // it is in line already
        val other = slots.firstOrNull { it.active && !it.cancelled && same(it.key, s.key) }
        if (other != null) { // another send to this device is on its way: these files join it, each once
            val more = (k?.giveUp(ids)?.mapNotNull { q -> fresh(s, q) } ?: ids.mapNotNull { s.items[it] }).map { i ->
                val u = if (unchecked) i.upload.copy(skipPrecheck = true) else i.upload
                if (toInbox) RunItem(u.copy(dest = null), i.queue.copy(dest = null)) else RunItem(u, i.queue)
            }
            s.moved += ids
            if (rows(s) { true }.isEmpty()) drop(s)
            join(other, more)
            return next()
        }
        if (k != null) {
            if (k.current().isEmpty()) adopt(s, k, k.store.read()) else QueueFiles.keyOfFile(k.store.file.name)?.let(left::remove)
            k.rearm(ids, before, toInbox)
        }
        s.still = null
        s.state = RunState.InLine
        s.waited = false
        if (s.engine != null) {
            s.redo = act
            s.redoRows = ids.toSet()
        }
        slots.remove(s) // to the end of the line
        slots.add(s)
        next()
    }

    private fun cancelLocked(s: Slot) {
        if (s.state != RunState.InLine) {
            s.cancelled = true
            s.keeper?.cancelLine() // at once: the next send to this PC finds no file of this one
            s.engine?.cancel()
            return
        }
        s.keeper?.cancelLine(s.redoRows)
        if (s.engine == null) drop(s) else {
            for (i in s.items.keys.filter { it !in s.given }) s.items.remove(i)
            stopWaiting(s)
        }
    }

    /** A Retry that stood in line goes back to what it was: a finished run. */
    private fun stopWaiting(s: Slot) {
        s.cancelled = false
        s.redo = null
        s.redoRows = emptySet()
        s.state = RunState.Finished
        s.ended = ++endings
    }

    /** Runs whose engine has ended are finished now, not when their last state comes round: their file is free after this. */
    private fun settle(): Boolean {
        var any = false
        for (s in slots.toList()) {
            val e = s.engine ?: continue
            if (s.state != RunState.Running && s.state != RunState.Parked) continue
            val st = e.state.value
            if (!st.phase.ended || e.isRunning) continue
            moveKey(s)
            if (e.isRunning) continue // it goes on with what waited under the PC's id
            any = true
            s.keeper?.onState(st)
            if (st.phase == Phase.Queued) s.keeper?.let(::leave)
            s.silentSince = -1
            stopWaiting(s)
        }
        return any
    }

    /** Who runs next. Called after every change. */
    private fun next() {
        settle()
        val r = slots.firstOrNull { it.state == RunState.Running }
        if (r == null) {
            slots.firstOrNull { it.active }?.let(::start)
        } else if (slots.any { it.active && it !== r }) {
            if (makeRoom(r)) slots.firstOrNull { it.active }?.let(::start)
        }
        for (s in slots) {
            if (s.state != RunState.InLine || s.waited) continue
            s.waited = true
            event("send.line", arrayOf("event" to "wait", "type" to s.target.type, "n" to s.files()))
            copy(s)
        }
        publish()
    }

    /** Somebody is in line behind [r]. True = [r] has stood aside. */
    private fun makeRoom(r: Slot): Boolean {
        val e = r.engine ?: return false
        if (e.state.value.phase != Phase.WaitingForPc || r.silentSince < 0) return false
        if (r.target.handsOver) {
            if (handed !== r) event("send.line", arrayOf("event" to "to_queue", "type" to r.target.type, "n" to r.files()))
            handed = r
            e.handOver() // ends as `Queued` in a moment, then the next one starts
            return false
        }
        val still = Limits23.PARK_AFTER_MS - (clock.nowMs() - r.silentSince)
        if (still > 0) {
            timer?.cancel()
            timer = scope.launch {
                delay(still)
                synchronized(this@SendRuns) { next() }
            }
            return false
        }
        e.park()
        if (e.isRunning) return false // it answered just now
        r.state = RunState.Parked
        r.silentSince = -1
        slots.remove(r)
        slots.add(r)
        event("send.line", arrayOf("event" to "wait", "type" to r.target.type, "n" to r.files()))
        r.waited = true
        return true
    }

    private fun start(s: Slot) {
        val parked = s.state == RunState.Parked
        if (s.waited) event("send.line", arrayOf("event" to "start", "type" to s.target.type, "n" to s.files()))
        s.waited = false
        s.state = RunState.Running
        if (handed === s) handed = null
        val e = s.engine ?: build(s)
        if (parked) {
            s.silentSince = clock.nowMs()
            e.resume()
        }
        s.redo?.invoke(e)
        s.redo = null
        s.redoRows = emptySet()
        give(s)
    }

    private fun build(s: Slot): UploadEngine {
        val to = s.target
        val e = UploadEngine(scope, { api(s.target) }, { rediscover(s.target) }, clock, config, log = log, onWaiting = { copy(s) }, event = event, target = to)
        s.engine = e
        val ev = newSendEvents()
        s.events = ev
        s.follow = scope.launch {
            e.state.collect {
                val st = synchronized(this@SendRuns) { follow(s, e) } ?: return@collect
                // Logging never stops the queue's state (Ph11b): an error here is only noted, and no lock is held.
                try {
                    ev?.onState(st)
                } catch (x: Exception) {
                    log("send events: $x")
                }
            }
        }
        return e
    }

    private fun follow(s: Slot, e: UploadEngine): EngineState? {
        val st = e.state.value // the newest: an older one says nothing any more
        if (s !in slots) return null
        if (st.phase.ended && e.isRunning) return null // the end of the run before Retry
        try {
            moveKey(s)
            if (s.active) s.keeper?.onState(st)
        } catch (x: Exception) {
            log("send queue: $x")
        }
        if (s.state == RunState.Running) {
            if (st.phase != Phase.WaitingForPc) s.silentSince = -1 else if (s.silentSince < 0) s.silentSince = clock.nowMs()
        }
        next()
        return st
    }

    /** The engine gets what it hasn't yet: for a PC what the queue file says, else what was handed over. */
    private fun give(s: Slot) {
        val more = (s.keeper?.current()?.filter { it.id !in s.given }?.mapNotNull { fresh(s, it) } ?: s.items.values.filter { it.id !in s.given })
        if (more.isEmpty()) return
        for (i in more) s.given += i.id
        if (s.resumed > 0) {
            onResume(s.batch, s.resumed, s.src)
            s.resumed = 0
        }
        try {
            s.events?.added(more.size, more.sumOf { it.upload.size }, s.key.name.ifBlank { null })
        } catch (e: Exception) {
            log("send events: $e")
        }
        s.engine?.add(more.map { it.upload })
    }

    /** The item as the queue has it now: a shared file that was copied while it waited is read from its copy. */
    private fun fresh(s: Slot, q: QueueItem): RunItem? {
        val have = s.items[q.id]
        if (have != null && (have.queue.ref == q.ref || !q.isCopy)) return RunItem(have.upload, q)
        val now = load(SendQueue(createdMs = 0, batch = s.batch, pc = QueuePc(name = ""), items = listOf(q))) { q.id }.firstOrNull() ?: return have
        return (if (have == null) now else RunItem(now.upload.copy(meta = have.upload.meta), q)).also { s.items[q.id] = it }
    }

    /** The first answer has told who the PC is: run, key and queue file move together, and what waits for it already joins. */
    private fun moveKey(s: Slot) {
        val now = s.engine?.device ?: return
        if (now == s.target.key) return
        s.target = s.target.copy(key = now)
        val k = s.keeper ?: return
        val file = QueueFiles.fileKey(now)
        val was = fileOf(s) ?: return
        if (file == was || !s.active) return
        val to = queues.store(file)
        if (s.cancelled) return
        val other = slots.firstOrNull { it !== s && it.active && fileOf(it) == file }
        val more = if (other != null) other.keeper?.current().orEmpty().mapNotNull { fresh(other, it) }
        else to.read()?.let { q -> load(q) { newId() } }.orEmpty()
        if (!k.moveTo(to, more.map { it.queue })) return
        queues.waits.move(was, file)
        if (other != null) {
            val ids = more.map { it.id }
            other.keeper?.giveUp(ids)
            if (other.engine == null) slots.remove(other) else {
                other.moved += ids
                stopWaiting(other)
                if (rows(other) { true }.isEmpty()) drop(other)
            }
        } else takeLeft(file)
        for (i in more) s.items[i.id] = i
        if (more.isNotEmpty()) give(s)
    }

    private fun notSent(s: Slot): EngineState {
        val rows = s.items.values.map { ItemRow(it.id, it.upload.name, it.upload.size, it.upload.original, ItemStatus.NotSent(StopReason.TimeLimit), it.upload.meta) }
        return EngineState(Phase.Finished, rows, 0, rows.sumOf { it.size }, 0, null, s.key.name.ifBlank { null },
            Summary(0, 0, 0, 0, 0, rows.size, 0, StopReason.TimeLimit), s.target.type)
    }

    private fun publish() {
        val out = slots.map { Run(it.id, it.target.copy(key = it.key), it.dest, it.state, it.shown(), it.files(), it.ended, if (it.active) fileOf(it) else null) }
        _runs.value = out
        _state.value = front(out)?.engine
    }

    companion object {
        /** The run the Transfer screen is about: the one that is running, else the one that ended last. */
        fun front(runs: List<Run>): Run? = runs.firstOrNull { it.state == RunState.Running }
            ?: runs.filter { it.state == RunState.Finished }.maxByOrNull { it.ended }

        /** Files not finished yet (the interrupted-transfer marker [A8]). */
        fun remaining(s: EngineState?): Int = s?.items?.count {
            it.status is ItemStatus.Waiting || it.status is ItemStatus.Checking || it.status is ItemStatus.Sending
        } ?: 0

        /** [s] without the rows that another run has taken over; what is left is a finished send. Pure. */
        fun without(s: EngineState, ids: Set<Long>): EngineState {
            val away = s.items.filter { it.id in ids }
            if (away.isEmpty()) return s
            val sum = s.summary?.let { x ->
                x.copy(
                    failed = x.failed - away.count { it.status is ItemStatus.Failed || it.status is ItemStatus.Unreadable },
                    notSent = x.notSent - away.count { it.status is ItemStatus.NotSent },
                    alreadyOnPc = x.alreadyOnPc - away.count { it.status is ItemStatus.AlreadyOnPc },
                )
            }
            val open = s.items.any { it.id !in ids && it.status is ItemStatus.NotSent }
            return s.copy(phase = if (s.phase == Phase.Queued) Phase.Finished else s.phase, items = s.items.filter { it.id !in ids },
                summary = if (open) sum else sum?.copy(stop = if (sum.stop == StopReason.Cancelled) sum.stop else null))
        }
    }
}
