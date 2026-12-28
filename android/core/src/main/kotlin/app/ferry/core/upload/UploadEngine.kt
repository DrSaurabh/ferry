package app.ferry.core.upload

import app.ferry.core.Clock
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.Devices
import app.ferry.core.model.CheckBatchReply
import app.ferry.core.model.CheckFile
import app.ferry.core.model.CheckResult
import app.ferry.core.model.PcInfo
import app.ferry.core.model.UploadReply
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone's upload queue (design §4.4, plan §3.2 "Engine algorithm").
 *
 * - Pre-check with `check-batch` (chunks of 500): duplicates → AlreadyOnPc; the summed `needed_bytes` larger than
 *   `free_bytes` stops the queue before anything is sent [B3]; an HTTP error / timeout while the PC answers
 *   `info` → upload unchecked [B4].
 * - Two workers claim rows strictly in selection order. Big-file gate [H15] [PB14]: a row > [EngineConfig.bigFileBytes]
 *   is claimed in its turn; from then on the other worker claims nothing until it has ended, and the big row starts
 *   as soon as the other worker is idle.
 * - Network failure → `info()`: unreachable → WaitingForPc (probe every 3 s, re-discover every 30 s, give up after
 *   30 min [B20]); reachable → up to 3 attempts; a mid-body drop with too little free space is disk full [B11].
 * - "Body fully sent" is remembered per row: a later `skipped` counts as Saved; Cancel waits ≤ 10 s for its reply [B18].
 * - File changed (size at open or [FerryException.SourceChanged]) → refresh once and retry, then Failed [B5].
 *
 * 2.3 (rule 0, design §1.7): **one engine is for one device**, its [target]. Bytes go only through a client whose `info`
 * answered as that device since the last lost connection ([ask], [checked]); anything else that answers at the address
 * counts as "not there". `503 busy` puts the row back for a few seconds, `503 closed` counts as "gone"; neither is a failure.
 *
 * Row state lives behind one lock (all critical sections are short and never suspend); workers, the PC prober and
 * the state publisher are coroutines in the caller's [scope]. State is published at most every
 * [EngineConfig.progressEveryMs] (and once more when the run finishes).
 */
class UploadEngine(
    private val scope: CoroutineScope,
    private val api: () -> FerryApi?,
    private val rediscover: suspend () -> FerryApi?,
    private val clock: Clock,
    private val config: EngineConfig = EngineConfig(),
    private val log: (String) -> Unit = {},
    /** Ph15 (M1): called once each time the engine enters `WaitingForPc` (the app copies shared items then). */
    private val onWaiting: () -> Unit = {},
    /** 2.2: catalogue event lines (`verify dir=up …`, plan §2.1); the app passes `AppGraph.event`. */
    private val event: (String, Array<out Pair<String, Any?>>) -> Unit = { _, _ -> },
    /** 2.3: no default on purpose: nobody builds an engine without saying for which device (PR3). */
    private val target: UploadTarget,
) {
    private class Row(var item: UploadItem) {
        var status: ItemStatus = ItemStatus.Waiting
        var checked = false
        var netFailures = 0
        var refreshed = false
        /** An earlier attempt of this row handed the PC every byte [B18]. */
        var bodySentOnce = false
        /** 2.2 (S2): the PC answered `422 hash_mismatch` once; the row is sent once more from the start. */
        var hashRetried = false
        /** Send anyway was used once on this row: a later duplicate answer is final (U4, Ph14). */
        var sentAnyway = false
        var startedMs = 0L
        /** 2.3: saved without its date (H240). */
        var dateLost = false
        /** Progress of the current attempt. */
        var sent = 0L
        var job: Job? = null
        var graceJob: Job? = null
        var cancelRequested = false
        val ready: Boolean get() = checked || item.skipPrecheck
    }

    private sealed interface Claim {
        object Done : Claim
        object Recheck : Claim
        class Wait(val version: Long) : Claim
        class Got(val row: Row) : Claim
    }

    private val lock = Any()
    private val rows = ArrayList<Row>()
    private var inFlight = 0
    private var bigRow: Row? = null
    private var stop: StopReason? = null
    private var waiting = false
    private var waitStart = 0L
    /** Waited before [waitStart] without the device having taken anything since (parked, or it answers but refuses). */
    private var waitedMs = 0L
    private var parked = false
    /** The wait began although the device answers `info` (`closed`, `wrong_device`): only a reply to a file ends the count. */
    private var refused = false
    /** The last thing heard from the device was that Ferry is closed there. */
    private var closedThere = false
    private var wrongLogged = false
    /** Since when the device takes no file, only answers `busy`; null = not so. */
    private var busySince: Long? = null
    /** Who this run is for; a name gets its id from the first answer (design §1.4). */
    private var key: DeviceKey = target.key
    /** The client whose `info` proved to be this run's device; null while waiting. The only one files are sent with. */
    private var checked: FerryApi? = null
    /** The client used last, asked again while waiting. */
    private var last: FerryApi? = null
    private var pcName: String? = target.key.name.ifBlank { null }
    private var runJob: Job? = null
    private var runScope: CoroutineScope? = null
    private var proberJob: Job? = null
    private var checkJob: Job? = null
    private var finishedFlag = false
    private var moved = 0L
    private val speed = SpeedMeter(config.speedWindowMs)
    private val checkMutex = Mutex()

    /** Scheduling-relevant changes (rows claimed/ended/added, gate opened/closed). */
    private val changes = MutableStateFlow(0L)

    /** Any change incl. progress: drives the state publisher. */
    private val dirty = MutableStateFlow(0L)
    private val pcAvailable = MutableStateFlow(true)
    private val finished = MutableStateFlow<Summary?>(null)

    private val _state = MutableStateFlow(
        EngineState(Phase.Idle, emptyList(), 0, 0, 0, null, pcName, null, target.type),
    )
    val state: StateFlow<EngineState> = _state

    /** 2.3: the device of this run; a key that was only a name has its id once the device has answered. */
    val device: DeviceKey get() = synchronized(lock) { key }

    // ------------------------------------------------------------------ public API

    /** Appends rows (one combined summary while running). */
    fun add(items: List<UploadItem>) {
        if (items.isEmpty()) return
        synchronized(lock) {
            for (it in items) rows += Row(it)
            log("add ${items.size} item(s)")
            bump()
            startIfIdle()
        }
    }

    /** Re-queues AlreadyOnPc rows with the pre-check skipped [A2] [B6]. */
    fun sendAnyway(ids: Collection<Long>) {
        val wanted = ids.toHashSet()
        synchronized(lock) {
            var any = false
            for (r in rows) {
                if (r.item.id in wanted && r.status is ItemStatus.AlreadyOnPc && !r.sentAnyway) {
                    r.sentAnyway = true // once per item (U4)
                    r.item = r.item.copy(skipPrecheck = true)
                    resetLocked(r)
                    any = true
                }
            }
            if (any) {
                bump()
                startIfIdle()
            }
        }
    }

    /**
     * 2.2 (M244(3)): "Send to Ferry inbox instead" — re-queues refused-program rows with no destination (the Ferry
     * inbox); they are checked again against the inbox. Other rows are untouched.
     */
    fun sendToInbox(ids: Collection<Long>) {
        val wanted = ids.toHashSet()
        synchronized(lock) {
            var any = false
            for (r in rows) {
                val st = r.status
                if (r.item.id in wanted && st is ItemStatus.Failed && st.reason == FailReason.ProgramRefused) {
                    r.item = r.item.copy(dest = null)
                    resetLocked(r)
                    r.checked = false
                    any = true
                }
            }
            if (any) {
                log("send ${wanted.size} refused item(s) to the Ferry inbox instead")
                bump()
                startIfIdle()
            }
        }
    }

    /** Re-queues Failed and NotSent rows (they are checked again). */
    fun retry() {
        synchronized(lock) {
            var any = false
            for (r in rows) {
                if (r.status is ItemStatus.Failed || r.status is ItemStatus.NotSent) {
                    resetLocked(r)
                    r.checked = false
                    any = true
                }
            }
            if (any) {
                bump()
                startIfIdle()
            }
        }
    }

    /** Rows not started → Cancelled; in-flight rows whose body is fully sent get ≤ 10 s for the reply [B18]. */
    fun cancel() {
        synchronized(lock) {
            if (!runningLocked()) return
            log("cancel")
            stopLocked(StopReason.Cancelled)
            for (r in rows) {
                if (r.status !is ItemStatus.Sending) continue
                r.cancelRequested = true
                val job = r.job
                if (job != null && r.sent >= r.item.size) {
                    r.graceJob = runScope?.launch {
                        delay(config.cancelGraceMs)
                        synchronized(lock) { r.job }?.cancel()
                    }
                } else {
                    job?.cancel()
                }
            }
        }
    }

    /** dataSync time limit [A6]: everything not finished → NotSent(TimeLimit), in-flight requests aborted. */
    fun stopForTimeLimit() {
        synchronized(lock) {
            if (!runningLocked()) return
            log("time limit")
            stopLocked(StopReason.TimeLimit)
            for (r in rows) {
                if (r.status !is ItemStatus.Sending) continue
                r.cancelRequested = true
                r.job?.cancel()
            }
        }
    }

    /**
     * Ph15 (M5, M14): the 10-min foreground wait or the dataSync time limit hands the rest over to the send queue:
     * everything not finished → NotSent(HandedOver), in-flight requests aborted, the run ends in `Phase.Queued`.
     */
    fun handOver() {
        synchronized(lock) {
            if (!runningLocked()) return
            log("hand-over")
            stopLocked(StopReason.HandedOver)
            for (r in rows) {
                if (r.status !is ItemStatus.Sending) continue
                r.cancelRequested = true
                r.job?.cancel()
            }
        }
    }

    /**
     * 2.3 (design §1.7): a run that is only waiting for its device makes room for another one: it stops looking, keeps its
     * rows and the time it has waited. [resume] goes on, looking at once. Both do nothing in any other state.
     */
    fun park() {
        synchronized(lock) {
            if (!runningLocked() || !waiting || parked) return
            log("parked")
            parked = true
            waitedMs += clock.nowMs() - waitStart
            proberJob?.cancel()
            proberJob = null
            bump()
        }
    }

    fun resume() {
        synchronized(lock) {
            if (!runningLocked() || !parked) return
            log("goes on after ${waitedMs / 1000} s of waiting")
            parked = false
            waitStart = clock.nowMs()
            proberJob = runScope?.launch { probeLoop(atOnce = true) }
            bump()
        }
    }

    /** The items a hand-over left for the send queue (NotSent(HandedOver)), in selection order. */
    fun handedOverItems(): List<UploadItem> = synchronized(lock) {
        rows.filter { it.status == ItemStatus.NotSent(StopReason.HandedOver) }.map { it.item }
    }

    suspend fun awaitFinished(): Summary = finished.filterNotNull().first()

    /**
     * True from an [add] / [retry] / [sendAnyway] that started a run until that run has finished. Read without
     * suspending, so `TransferService`'s idle check cannot mistake a run that has just been started (state not
     * published yet) for a finished one [PB10] (Ph5a, B43).
     */
    val isRunning: Boolean get() = synchronized(lock) { runningLocked() && !parked }

    // ------------------------------------------------------------------ run

    private fun runningLocked() = runJob?.isActive == true && !finishedFlag

    private fun startIfIdle() {
        if (runningLocked()) return
        stop = null
        finishedFlag = false
        finished.value = null
        waiting = false
        waitedMs = 0
        parked = false
        refused = false
        closedThere = false
        busySince = null
        checked = null
        pcAvailable.value = true
        speed.reset()
        runJob = scope.launch { runAll() }
    }

    private suspend fun runAll(): Unit = coroutineScope {
        synchronized(lock) { runScope = this }
        val publisher = launch { publishLoop() }
        try {
            while (true) {
                if (connect()) {
                    coroutineScope { repeat(config.workers) { launch { worker() } } }
                }
                val done = synchronized(lock) {
                    proberJob?.cancel()
                    if (stop == null && rows.any { it.status is ItemStatus.Waiting || it.status is ItemStatus.Checking }) {
                        false // rows were added just as the workers ended
                    } else {
                        finishLocked()
                        true
                    }
                }
                if (done) break
            }
        } finally {
            publisher.cancel()
        }
    }

    /** First contact: [ask] (OldPc stops everything [B15]); no answer, or another device → WaitingForPc. False = stopped. */
    private suspend fun connect(): Boolean {
        val known = synchronized(lock) { last } ?: api()
        var why = "no PC known yet"
        if (known != null) {
            try {
                ask(known)
                return true
            } catch (e: FerryException.OldPc) {
                stopWith(StopReason.OldPc)
                return false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                why = "info: $e"
                if (e !is FerryException.WrongDevice) {
                    enterWaiting(why)
                    return true
                }
            }
        }
        // nobody known, or another device at that address: look for this run's own one now, not in 30 s
        val found = safeRediscover()
        if (found == null) {
            enterWaiting(why)
            return true
        }
        return try {
            ask(found)
            true
        } catch (e: FerryException.OldPc) {
            stopWith(StopReason.OldPc)
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            enterWaiting("info: $e")
            true
        }
    }

    /**
     * Rule 0 (design §1.7): `info` of [a]. Only the device of this run may answer; then [a] is the client files are sent
     * with. Another one → [FerryException.WrongDevice].
     */
    private suspend fun ask(a: FerryApi): PcInfo {
        val info = try {
            a.info()
        } catch (e: FerryException.Closed) {
            synchronized(lock) { closedThere = true }
            throw e
        }
        val right = synchronized(lock) {
            val ok = if (key.unknown) info.deviceType == target.type
            else Devices.fits(key, info.id, info.name, info.deviceType) && (key.id != null || info.deviceType == target.type)
            if (ok) {
                if (key.id == null) key = DeviceKey.of(info.id, info.name.ifBlank { key.name })
                pcName = info.name
                checked = a
                last = a
                wrongLogged = false
            }
            ok
        }
        if (!right) {
            wrongDevice()
            throw FerryException.WrongDevice()
        }
        return info
    }

    /** Once per time the device is away, not for every try. */
    private fun wrongDevice() {
        val k = synchronized(lock) {
            if (wrongLogged) return
            wrongLogged = true
            key
        }
        event("device", arrayOf("event" to "wrong_device", "id" to Devices.short(k), "type" to target.type))
    }

    private suspend fun worker() {
        while (true) {
            pcAvailable.first { it }
            if (!ensureChecked()) continue
            when (val c = claim()) {
                Claim.Done -> return
                Claim.Recheck -> continue
                is Claim.Wait -> changes.first { it != c.version }
                is Claim.Got -> send(c.row)
            }
        }
    }

    private fun claim(): Claim {
        synchronized(lock) {
            return claimLocked()
        }
    }

    private fun claimLocked(): Claim {
        if (stop != null) return Claim.Done
        if (!pcAvailable.value || bigRow != null) return Claim.Wait(changes.value)
        val next = rows.firstOrNull { it.status is ItemStatus.Waiting || it.status is ItemStatus.Checking }
            ?: return if (inFlight == 0) Claim.Done else Claim.Wait(changes.value)
        if (next.status is ItemStatus.Checking) return Claim.Wait(changes.value)
        if (!next.ready) return Claim.Recheck
        next.status = ItemStatus.Sending(0, next.item.size)
        next.sent = 0
        next.startedMs = clock.nowMs()
        next.cancelRequested = false
        inFlight++
        if (next.item.size > config.bigFileBytes) bigRow = next
        bump()
        return Claim.Got(next)
    }

    // ------------------------------------------------------------------ pre-check (step 3)

    private fun needsCheck(r: Row) = r.status is ItemStatus.Waiting && !r.checked && !r.item.skipPrecheck

    /** True: go on and claim. False: loop (the engine is now waiting for the PC or stopped). */
    private suspend fun ensureChecked(): Boolean {
        if (synchronized(lock) { rows.none { needsCheck(it) } }) return true
        checkMutex.withLock {
            val batch = synchronized(lock) {
                if (stop != null) return true
                val b = rows.filter { needsCheck(it) }
                for (r in b) r.status = ItemStatus.Checking
                if (b.isNotEmpty()) bump()
                b
            }
            if (batch.isEmpty()) return true
            val a = synchronized(lock) { checked }
            if (a == null) {
                revert(batch)
                enterWaiting("no PC for check-batch")
                return false
            }
            var needed = 0L
            var free: Long? = null
            // Results are applied only after the last chunk, together with the space decision, so the other
            // worker cannot claim a row before "needed > free" has been checked [B3] (Ph2b run 1).
            val results = ArrayList<Pair<Row, CheckResult>>(batch.size)
            var unchecked: List<Row> = emptyList()
            // 2.2 (X3): one check-batch per destination folder (a "Send to Ferry inbox instead" row joins the inbox's).
            val chunks = batch.groupBy { it.item.dest }.values.flatMap { it.chunked(config.checkChunk) }
            for ((index, chunk) in chunks.withIndex()) {
                val reply: CheckBatchReply = try {
                    checkCall(a, chunk)
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    revert(batch)
                    return false
                } catch (e: Exception) {
                    val away = e is FerryException.Unreachable || e is FerryException.Closed || e is FerryException.WrongDevice
                    if (!away && answers(a)) {
                        // [B4] the PC is there but could not check: upload unchecked (its hash still dedupes)
                        log("check-batch failed ($e); uploading unchecked")
                        unchecked = chunks.drop(index).flatten()
                        break
                    }
                    revert(batch)
                    if (e is FerryException.WrongDevice) wrongDevice()
                    enterWaiting("check-batch: $e", e)
                    return false
                }
                for ((k, r) in chunk.withIndex()) results += r to reply.results[k]
                needed += reply.neededBytes
                if (reply.freeBytes != null) free = reply.freeBytes
            }
            synchronized(lock) {
                for ((r, res) in results) {
                    if (r.status !is ItemStatus.Checking) continue // cancelled or stopped meanwhile
                    r.checked = true
                    val dup = res.duplicate
                    r.status = if (dup != null) ItemStatus.AlreadyOnPc(dup, r.sentAnyway, res.loc) else ItemStatus.Waiting
                }
                for (r in unchecked) {
                    if (r.status !is ItemStatus.Checking) continue
                    r.checked = true
                    r.status = ItemStatus.Waiting
                }
                val f = free
                if (f != null && needed > f) {
                    log("not enough space: needed $needed, free $f")
                    stopLocked(StopReason.DiskFull(needed - f)) // [B3] nothing sent
                }
                bump()
            }
            return true
        }
    }

    private suspend fun checkCall(a: FerryApi, chunk: List<Row>): CheckBatchReply = supervisorScope {
        val files = chunk.map { CheckFile(it.item.name, it.item.size, it.item.mtimeMs) }
        val dest = chunk.first().item.dest
        val header = checkBatchHeader(chunk.map { it.item })
        val d = async { if (dest == null) a.checkBatch(files, header) else a.checkBatch(files, header, dest) }
        synchronized(lock) {
            checkJob = d
            if (stop != null) d.cancel()
        }
        try {
            d.await()
        } finally {
            synchronized(lock) { checkJob = null }
        }
    }

    private fun revert(batch: List<Row>): Unit = synchronized(lock) {
        for (r in batch) if (r.status is ItemStatus.Checking) r.status = ItemStatus.Waiting
        bump()
    }

    // ------------------------------------------------------------------ one upload (step 5)

    private suspend fun send(row: Row) {
        if (row === synchronized(lock) { bigRow }) {
            // [H15] [PB14] start as soon as the other worker is idle
            while (true) {
                var v = -1L
                synchronized(lock) {
                    if (row.cancelRequested || stop != null) {
                        endLocked(row, statusFor(stop ?: StopReason.Cancelled))
                        return
                    }
                    if (inFlight > 1) v = changes.value
                }
                if (v < 0) break
                changes.first { it != v }
            }
        }
        val a = synchronized(lock) { checked }
        if (a == null) {
            synchronized(lock) { requeueLocked(row) }
            enterWaiting("no PC for upload")
            return
        }
        val item = synchronized(lock) { row.item }
        val opened = try {
            item.source.open()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FerryException.OriginalUnreadable) { // [PB5] never fall back to the redacted stream
            synchronized(lock) { endLocked(row, ItemStatus.Failed(FailReason.CantReadOriginal, e.cause?.toString())) }
            return
        } catch (e: Exception) {
            // Ph15 (M1): a queued item that can't be opened any more (grant lost, photo deleted): the rest continues.
            val st = if (item.ref != null) ItemStatus.Unreadable else ItemStatus.Failed(FailReason.CantRead, (e.cause ?: e).toString())
            if (item.ref != null) log("${item.name}: unreadable (${item.ref}): ${e.cause ?: e}")
            synchronized(lock) { endLocked(row, st) }
            return
        }
        if (opened.length >= 0 && opened.length != item.size) {
            closeQuietly(opened)
            log("${item.name}: size ${opened.length} at open, expected ${item.size}")
            fileChanged(row)
            return
        }
        val outcome: Result<UploadReply> = try {
            supervisorScope {
                val d = async { a.upload(item, opened) { progress(row, it) } }
                val cancelNow = synchronized(lock) {
                    row.job = d
                    row.cancelRequested && row.graceJob == null
                }
                if (cancelNow) d.cancel()
                try {
                    Result.success(d.await())
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    Result.failure(e)
                } catch (e: Throwable) {
                    Result.failure(e)
                }
            }
        } finally {
            closeQuietly(opened)
            synchronized(lock) {
                row.job = null
                row.graceJob?.cancel()
                row.graceJob = null
            }
        }
        val reply = outcome.getOrNull()
        if (reply != null) {
            if (reply.verified == true) {
                val again = synchronized(lock) { row.hashRetried }
                event("verify", arrayOf("dir" to "up", "result" to if (again) "retry_ok" else "ok", "size" to item.size))
            }
            synchronized(lock) {
                waitedMs = 0 // it took a file (or has it): the next wait counts from zero
                refused = false
                closedThere = false
                busySince = null
                row.dateLost = reply.dateKept == false && reply.result != "skipped"
                // 2.2 (B12): the PC's own check is the second line of defence; the row keeps the worse answer.
                val meta = row.item.meta
                if (meta != null && meta.media && meta.gps != Gps.Removed && LocationLoss.pcSaysLost(meta.gps, reply.gps)) {
                    row.item = row.item.copy(meta = meta.copy(gps = Gps.Removed))
                }
                val ok = reply.verified == true
                val st = when (reply.result) {
                    "saved" -> ItemStatus.Saved(reply.savedAs, false, reply.loc, ok)
                    "renamed" -> ItemStatus.Saved(reply.savedAs, true, reply.loc, ok)
                    // [B18] an earlier attempt delivered every byte: this transfer did save it
                    else -> if (row.bodySentOnce) ItemStatus.Saved(reply.savedAs, false, reply.loc, ok)
                    else ItemStatus.AlreadyOnPc(reply.savedAs, row.sentAnyway, reply.loc) // U4: final after Send anyway
                }
                endLocked(row, st)
            }
            return
        }
        failed(row, a, outcome.exceptionOrNull()!!)
    }

    private suspend fun failed(row: Row, a: FerryApi, e: Throwable) {
        synchronized(lock) {
            if (row.cancelRequested || e is CancellationException) {
                endLocked(row, statusFor(stop ?: StopReason.Cancelled))
                return
            }
        }
        val name = row.item.name
        when (e) {
            is FerryException.SourceChanged -> {
                log("$name: file changed while sending")
                fileChanged(row)
            }
            is FerryException.OriginalUnreadable -> end(row, ItemStatus.Failed(FailReason.CantReadOriginal, e.cause?.toString()))
            is FerryException.SourceUnreadable -> end(row, ItemStatus.Failed(FailReason.CantRead, e.cause?.toString()))
            is FerryException.HashMismatch -> hashMismatch(row)
            is FerryException.DiskFull -> {
                log("$name: 507 disk full")
                stopWith(StopReason.DiskFull(null))
                end(row, ItemStatus.NotSent(StopReason.DiskFull(null)))
            }
            is FerryException.OldPc -> {
                stopWith(StopReason.OldPc)
                end(row, ItemStatus.NotSent(StopReason.OldPc))
            }
            is FerryException.BadDestination -> {
                log("$name: 409 bad_destination ${e.serverMessage}")
                end(row, ItemStatus.Failed(FailReason.BadDestination, e.serverMessage))
            }
            is FerryException.ProgramRefused -> {
                log("$name: 409 bad_name (program outside the inbox)")
                end(row, ItemStatus.Failed(FailReason.ProgramRefused, e.text))
            }
            is FerryException.Busy -> busy(row)
            is FerryException.Closed, is FerryException.WrongDevice -> { // as if it went away; the row keeps its place
                log("$name: ${e.message}")
                if (e is FerryException.WrongDevice) wrongDevice()
                synchronized(lock) { requeueLocked(row) }
                enterWaiting("upload: $e", e)
            }
            is FerryException.NoAccess -> {
                log("$name: 403 no_access")
                end(row, ItemStatus.Failed(FailReason.NoAccess))
            }
            is FerryException.Http -> {
                log("$name: HTTP ${e.code} ${e.serverMessage}")
                val reason = when (e.code) {
                    413 -> if (target.type == Device.PC) FailReason.BadRequest else FailReason.TooBig
                    400, 411 -> FailReason.BadRequest
                    else -> FailReason.PcError
                }
                end(row, ItemStatus.Failed(reason, e.serverMessage))
            }
            is FerryException.Unreachable, is FerryException.ConnectionLost, is FerryException.Timeout -> netFailure(row, a, e as FerryException)
            is FerryException.BadReply -> end(row, ItemStatus.Failed(FailReason.PcError, e.message))
            else -> end(row, ItemStatus.Failed(FailReason.PcError, e.toString()))
        }
    }

    /**
     * 2.3 (design §2.5): the device has no room for another upload right now. The row goes back, this worker tries again after
     * a few seconds. As long as another file of this run is moving that is fine; with nothing moving for the whole limit the
     * device counts as gone.
     */
    private suspend fun busy(row: Row) {
        val now = clock.nowMs()
        val over = synchronized(lock) {
            requeueLocked(row)
            val since = busySince ?: now.also { busySince = it }
            // two rows that are both refused are "in flight" for a moment, too: only a file on its way for longer counts
            now - since >= target.waitLimitMs && rows.none { it.status is ItemStatus.Sending && now - it.startedMs > config.busyRetryMs * 2 }
        }
        log("${row.item.name}: 503 busy")
        if (over) {
            giveUp()
            return
        }
        withTimeoutOrNull(config.busyRetryMs) { changes.first { synchronized(lock) { stop != null } } }
    }

    /** Step 6. */
    private suspend fun netFailure(row: Row, a: FerryApi, e: FerryException) {
        val bytesInFlight: Boolean
        synchronized(lock) {
            bytesInFlight = row.sent > 0 || (e is FerryException.ConnectionLost && e.bytesSent > 0)
            val bodySent = (row.sent >= row.item.size && row.sent > 0) ||
                (e is FerryException.ConnectionLost && e.bodyFullySent) ||
                (e is FerryException.Timeout && e.phase == "response")
            if (bodySent) row.bodySentOnce = true
        }
        log("${row.item.name}: $e (sent ${row.sent})")
        val info = try {
            ask(a)
        } catch (x: FerryException.OldPc) {
            stopWith(StopReason.OldPc)
            end(row, ItemStatus.NotSent(StopReason.OldPc))
            return
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            null
        }
        if (info == null) {
            synchronized(lock) { requeueLocked(row) }
            enterWaiting("upload: $e")
            return
        }
        val free = info.freeBytes
        if (bytesInFlight && free != null && free < row.item.size + config.diskMargin) { // [B11]
            log("${row.item.name}: dropped mid-body and PC has $free bytes free: disk full")
            stopWith(StopReason.DiskFull(null))
            end(row, ItemStatus.NotSent(StopReason.DiskFull(null)))
            return
        }
        synchronized(lock) {
            row.netFailures++
            if (row.netFailures >= config.maxNetFailures) {
                endLocked(row, ItemStatus.Failed(FailReason.ConnectionKeptDropping, e.toString()))
            } else {
                requeueLocked(row)
            }
        }
    }

    /**
     * 2.2 (S2, design §7.2): the PC kept nothing. Send the item once more from the start; a second mismatch →
     * Failed(NotIntact), row "Couldn't send intact — try again". Each mismatch is a `verify … result=mismatch`
     * line (two for one item = signal G13); the give-up adds `result=failed`.
     */
    private fun hashMismatch(row: Row) {
        val item = synchronized(lock) { row.item }
        event("verify", arrayOf("dir" to "up", "result" to "mismatch", "size" to item.size, "name" to item.name))
        val again = synchronized(lock) {
            val was = row.hashRetried
            row.hashRetried = true
            if (!was) requeueLocked(row)
            was
        }
        if (again) {
            event("verify", arrayOf("dir" to "up", "result" to "failed", "size" to item.size, "name" to item.name))
            end(row, ItemStatus.Failed(FailReason.NotIntact))
        } else {
            log("${item.name}: 422 hash mismatch, sending once more")
        }
    }

    /** [B5] refresh size + date once and retry; the second time → Failed(FileChanged). */
    private fun fileChanged(row: Row) {
        val again = synchronized(lock) { row.refreshed }
        if (again) {
            end(row, ItemStatus.Failed(FailReason.FileChanged))
            return
        }
        val meta = try {
            row.item.source.refresh()
        } catch (e: Exception) {
            end(row, ItemStatus.Failed(FailReason.CantRead, e.toString()))
            return
        }
        synchronized(lock) {
            row.refreshed = true
            row.item = row.item.copy(size = meta.size, mtimeMs = meta.mtimeMs)
            requeueLocked(row)
        }
    }

    private fun progress(row: Row, sent: Long): Unit = synchronized(lock) {
        val delta = sent - row.sent
        if (delta > 0) {
            moved += delta
            speed.add(clock.nowMs(), moved)
        }
        row.sent = sent
        if (row.status is ItemStatus.Sending) row.status = ItemStatus.Sending(sent, row.item.size)
        dirty.value = dirty.value + 1
    }

    // ------------------------------------------------------------------ waiting for the PC (step 6)

    /** [cause]: the device (or another one) answered and refused; then only a file it takes ends the count of the wait. */
    private fun enterWaiting(why: String, cause: Exception? = null) {
        val k = synchronized(lock) {
            if (stop != null) return
            if (cause != null) refused = true
            if (cause is FerryException.Closed) closedThere = true
            checked = null
            if (waiting) return
            waiting = true
            waitStart = clock.nowMs()
            pcAvailable.value = false
            log("waiting for PC: $why")
            bump()
            proberJob = runScope?.launch { probeLoop() }
            key
        }
        if (target.type != Device.PC) event("device", arrayOf("event" to "gone", "id" to Devices.short(k), "type" to target.type, "in_use" to "yes"))
        try {
            onWaiting()
        } catch (e: Exception) {
            log("onWaiting: $e")
        }
    }

    /** [atOnce]: after [resume] look before the first pause and before the limit counts, wherever the device may be now. */
    private suspend fun probeLoop(atOnce: Boolean = false) {
        var lastRediscover = synchronized(lock) { waitStart }
        var first = atOnce
        while (true) {
            if (!first) delay(config.probeEveryMs)
            val now = clock.nowMs()
            if (!first && synchronized(lock) { waitedMs + now - waitStart } >= target.waitLimitMs) {
                log("PC not found for ${target.waitLimitMs / 60_000} min")
                giveUp()
                return
            }
            var found: FerryApi? = null
            if (first || now - lastRediscover >= config.rediscoverEveryMs) {
                lastRediscover = now
                found = safeRediscover()
                if (found != null) synchronized(lock) { last = found }
            }
            first = false
            // the one just found, where the app sees it now, where it was: whoever answers must be this run's device
            val places = listOfNotNull(found, api(), synchronized(lock) { last }).distinctBy { it.base }
            var ok = false
            for (a in places) {
                ok = try {
                    ask(a)
                    true
                } catch (e: FerryException.OldPc) {
                    if (places.size > 1) continue // that address has another PC now
                    stopWith(StopReason.OldPc)
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                if (ok) break
            }
            if (ok) {
                synchronized(lock) {
                    if (parked || !waiting) return // parked while it answered: [resume] looks again
                    waitedMs = if (refused) waitedMs + clock.nowMs() - waitStart else 0
                    waiting = false
                    proberJob = null
                    pcAvailable.value = true
                    bump()
                }
                log("PC is back")
                return
            }
        }
    }

    /** The limit is over: a PC's rest waits in its queue; a phone's or TV's run ends (design §2.5). */
    private fun giveUp() = stopWith(when { // [B20], M5
        target.handsOver -> StopReason.HandedOver
        synchronized(lock) { closedThere } -> StopReason.Closed
        else -> StopReason.PcNotFound
    })

    private suspend fun answers(a: FerryApi): Boolean = try {
        ask(a)
        true
    } catch (e: FerryException.OldPc) {
        stopWith(StopReason.OldPc)
        false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private suspend fun safeRediscover(): FerryApi? = try {
        rediscover()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("rediscover: $e")
        null
    }

    // ------------------------------------------------------------------ row bookkeeping (under lock)

    private fun bump() {
        changes.value = changes.value + 1
        dirty.value = dirty.value + 1
    }

    private fun statusFor(reason: StopReason): ItemStatus =
        if (reason == StopReason.Cancelled) ItemStatus.Cancelled else ItemStatus.NotSent(reason)

    private fun end(row: Row, status: ItemStatus): Unit = synchronized(lock) { endLocked(row, status) }

    private fun endLocked(row: Row, status: ItemStatus) {
        row.status = status
        row.job = null
        inFlight--
        if (bigRow === row) bigRow = null
        bump()
    }

    /** Back in the queue at its place (or NotSent/Cancelled when the queue has stopped). */
    private fun requeueLocked(row: Row) {
        endLocked(row, if (stop != null || row.cancelRequested) statusFor(stop ?: StopReason.Cancelled) else ItemStatus.Waiting)
    }

    private fun resetLocked(r: Row) {
        r.status = ItemStatus.Waiting
        r.netFailures = 0
        r.refreshed = false
        r.hashRetried = false
        r.dateLost = false
        r.cancelRequested = false
        r.sent = 0
    }

    private fun stopWith(reason: StopReason): Unit = synchronized(lock) { stopLocked(reason) }

    private fun stopLocked(reason: StopReason) {
        if (stop != null) return
        stop = reason
        for (r in rows) {
            if (r.status is ItemStatus.Waiting || r.status is ItemStatus.Checking) r.status = statusFor(reason)
        }
        checkJob?.cancel()
        proberJob?.cancel()
        proberJob = null
        waiting = false
        parked = false
        pcAvailable.value = true
        bump()
    }

    private fun finishLocked() {
        for (r in rows) {
            if (r.status is ItemStatus.Waiting || r.status is ItemStatus.Checking) r.status = statusFor(stop ?: StopReason.Cancelled)
        }
        finishedFlag = true
        waiting = false
        val s = summaryLocked()
        log("finished: $s")
        _state.value = snapshotLocked()
        finished.value = s
    }

    // ------------------------------------------------------------------ state (step 8)

    private suspend fun publishLoop() {
        var seen = -1L
        while (true) {
            // also refresh about once a second without changes, so the speed falls during a stall
            seen = withTimeoutOrNull(1_000) { dirty.first { it != seen } } ?: seen
            // Written under the lock, too: else the end of the run could come in between, and this older state would
            // stand over "Finished" for ever (docs/build/2.3/sendruns.md).
            synchronized(lock) { if (!finishedFlag) _state.value = snapshotLocked() }
            delay(config.progressEveryMs)
        }
    }

    private fun snapshotLocked(): EngineState {
        val items = rows.map { ItemRow(it.item.id, it.item.name, it.item.size, it.item.original, it.status, it.item.meta) }
        var total = 0L
        var sent = 0L
        var checking = false
        for (r in rows) {
            when (val st = r.status) {
                is ItemStatus.Saved -> {
                    total += r.item.size
                    sent += r.item.size
                }
                is ItemStatus.Sending -> {
                    total += r.item.size
                    sent += st.sent
                }
                ItemStatus.Waiting -> total += r.item.size
                ItemStatus.Checking -> {
                    total += r.item.size
                    checking = true
                }
                else -> {}
            }
        }
        val phase = when {
            finishedFlag && stop == StopReason.HandedOver -> Phase.Queued
            finishedFlag -> Phase.Finished
            waiting -> Phase.WaitingForPc
            checking -> Phase.Checking
            runJob?.isActive == true -> Phase.Sending
            else -> Phase.Idle
        }
        val now = clock.nowMs()
        val bps = if (phase == Phase.Sending) speed.bytesPerSecond(now) else 0L
        val eta = if (bps > 0) (total - sent + bps - 1) / bps else null
        return EngineState(phase, items, sent, total, bps, eta, pcName, if (finishedFlag) summaryLocked() else null, target.type)
    }

    private fun summaryLocked(): Summary {
        var saved = 0
        var renamed = 0
        var already = 0
        var withoutLocation = 0
        var sharedWithout = 0
        var withoutDate = 0
        var failed = 0
        var notSent = 0
        var cancelled = 0
        for (r in rows) {
            when (val st = r.status) {
                is ItemStatus.Saved -> {
                    saved++
                    if (st.renamed) renamed++
                    if (r.dateLost) withoutDate++
                    if (LocationLoss.lost(r.item.original, r.item.meta)) {
                        withoutLocation++
                        if (r.item.meta?.shared == true) sharedWithout++
                    }
                }
                is ItemStatus.AlreadyOnPc -> already++
                is ItemStatus.Failed -> failed++
                is ItemStatus.NotSent -> notSent++
                ItemStatus.Cancelled -> cancelled++
                ItemStatus.Unreadable -> failed++
                else -> {}
            }
        }
        return Summary(saved, renamed, already, withoutLocation, failed, notSent, cancelled, stop, sharedWithout, withoutDate)
    }

    private fun closeQuietly(c: java.io.Closeable) {
        try {
            c.close()
        } catch (e: Exception) {
            // ignore
        }
    }
}

/** `X-Ferry-Batch: <id>;0;<n>` for a check-batch chunk: the first item that carries a batch id (Ph14, M10). */
internal fun checkBatchHeader(items: List<UploadItem>): String? {
    val b = items.firstNotNullOfOrNull { it.meta?.batch } ?: return null
    val parts = b.split(';')
    return if (parts.size == 3) "${parts[0]};0;${parts[2]}" else null
}
