package app.ferry.core.download

import app.ferry.core.Clock
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.Devices
import app.ferry.core.fs.FsLoc
import app.ferry.core.model.OutFile
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.core.net.HashWait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

sealed interface DownloadStatus {
    object Queued : DownloadStatus
    data class Running(val got: Long, val total: Long) : DownloadStatus

    /** 2.2 (S2, M209(3)): all bytes are in; waiting for the PC's hash ("Checking…"). */
    object Checking : DownloadStatus
    data class Done(val savedAs: String, val openUri: String) : DownloadStatus

    /** [message] is one of the [DownloadFail] codes; `:app` maps it to words (§4.12). */
    data class Failed(val message: String) : DownloadStatus
    object Cancelled : DownloadStatus
}

/** Codes of [DownloadStatus.Failed] (the UI never shows exception text, plan §3.4). */
object DownloadFail {
    const val NOT_ENOUGH_SPACE = "not_enough_space"
    const val PC_NOT_FOUND = "pc_not_found"
    const val KEPT_DROPPING = "connection_kept_dropping"
    const val GONE_FROM_PC = "gone_from_pc"
    const val CHANGED_ON_PC = "changed_on_pc"
    const val PC_ERROR = "pc_error"
    const val CANT_SAVE = "cant_save"

    /** 2.2 (S2): two hash mismatches; nothing kept ("Couldn't copy intact"). */
    const val NOT_INTACT = "not_intact"

    /** 2.2 (M209(3)): no hash answer in time; nothing kept ("Couldn't check <name> — try again"). */
    const val NOT_CHECKED = "not_checked"
}

/**
 * Outbox downloads, one at a time (design §4.5, plan §3.2):
 * - every attempt gets a fresh sink from `sinkFactory` (which throws `NotEnoughSpace` when the phone is too full);
 * - the body must be exactly `file.size` bytes, else the sink is aborted, never committed [B7];
 * - a network drop (incl. a silent stall, noticed by the client's 30 s read timeout [PB11]) aborts the sink, then:
 *   PC still answers → start again from zero at once (3 drops in a row → Failed); PC gone → wait for it
 *   (probe `info()` every 3 s, call [find] every 30 s, give up after 30 min) and start again from zero in a
 *   fresh sink [H20]. There is no resume.
 * - 2.3 (rule 0, design §1.7): **every download belongs to the device it was tapped on** ([Source.device]). Before each
 *   attempt `info` must answer as that device; anything else counts as "not there". So a download that broke off never goes
 *   on from another PC, phone or TV, whatever is chosen or connected by then. If the device is silent for a minute and
 *   files of another one wait, those go first.
 * - cancel aborts the sink (after its stream is closed [PB17]).
 * [api] = a client for that device if one is at hand; [find] is the re-discovery call (like the upload engine's
 * `rediscover`); a client it returns is used for that device from then on.
 * - 2.2 (S2, design §7.2, M209): the bytes are hashed while written; before the sink is committed the PC's hash is
 *   asked ([VerifiedDownload], status [DownloadStatus.Checking]); mismatch → aborted, downloaded once more, a second
 *   mismatch → Failed(NOT_INTACT); changed on the PC → Failed(CHANGED_ON_PC); no answer in time → Failed(NOT_CHECKED).
 *   A PC without the hash endpoint (2.1, M223) → committed unverified, as in 2.1. Events `verify dir=down …`.
 */
class DownloadQueue(
    private val scope: CoroutineScope,
    private val api: (DeviceKey) -> FerryApi?,
    private val find: suspend (DeviceKey) -> FerryApi?,
    private val clock: Clock,
    private val waitLimitMs: Long = 30 * 60_000L,
    private val probeEveryMs: Long = 3_000,
    private val rediscoverEveryMs: Long = 30_000,
    private val maxNetFailures: Int = 3,
    /** 2.3: a silent device lets the files of another one go first after this time. */
    private val stepAsideMs: Long = 60_000,
    private val progressEveryMs: Long = 250,
    private val log: (String) -> Unit = {},
    /** 2.2: catalogue event lines (`verify dir=down …`, plan §2.1); the app passes `AppGraph.event`. */
    private val event: (String, Array<out Pair<String, Any?>>) -> Unit = { _, _ -> },
    /** Tests: the hash wait (M209(3): max(120 s, size / 50 MB/s)) and the pause between asks. */
    private val hashLimitMs: (Long) -> Long = VerifiedDownload::waitLimitMs,
    private val hashRetryMs: Long = 3_000,
) {
    /**
     * Where a download comes from: the device (2.3) and there the outbox (2.1, `outbox/<id>/hash`) or any file
     * ([Source.Fs], `fs/hash`). Both are keyed by [OutFile.id]; the app gives explorer files their own ids.
     */
    sealed interface Source {
        val device: DeviceKey

        /** [id] = its number in that device's outbox; every PC counts from 1, so the row has an id of its own (CS301). null = the same. */
        data class Outbox(override val device: DeviceKey, val id: Int? = null) : Source
        /** [quiet] = a phone's or TV's file: its name stays out of the log. */
        data class Fs(override val device: DeviceKey, val loc: FsLoc, val quiet: Boolean = false) : Source
    }

    private class Entry(val file: OutFile, val source: Source, val sinkFactory: (OutFile) -> DownloadSink) {
        /** Whose file it is; a key that is only a name (2.2) gets the id with the first answer. */
        @Volatile var device: DeviceKey = source.device

        /** What the log may call it (D§12: no names of other people's files). */
        val label: String? = file.name.takeIf { (source as? Source.Fs)?.quiet != true }
        val said: String get() = label ?: "a file"

        /** Its device was silent for this long in the turns before; and since when it answers but gives nothing. */
        var waitedMs = 0L
        var refusedSince: Long? = null
        var cancelled = false
    }

    private val lock = Any()
    private val pending = ArrayDeque<Entry>()
    private var current: Entry? = null
    private var currentJob: Job? = null
    private var runner: Job? = null
    private val found = HashMap<String, FerryApi>()

    private val _state = MutableStateFlow<Map<Int, DownloadStatus>>(emptyMap())
    val state: StateFlow<Map<Int, DownloadStatus>> = _state.asStateFlow()

    private val _waiting = MutableStateFlow(false)

    /** True while a download waits for the PC to come back (Ph3a, B33: the UI says "Waiting for the PC…"). */
    val waitingForPc: StateFlow<Boolean> = _waiting.asStateFlow()

    /** Whose file is being loaded or waited for now. */
    val device: DeviceKey? get() = synchronized(lock) { current }?.device

    /** 2.2 (Ph27a): [file].url is the source's file URL (`FerryApi.fsFileUrl` for [Source.Fs]). */
    fun enqueue(file: OutFile, source: Source, sinkFactory: (OutFile) -> DownloadSink) {
        synchronized(lock) {
            val st = _state.value[file.id]
            if (st is DownloadStatus.Queued || st is DownloadStatus.Running || st is DownloadStatus.Checking) return // already in the queue
            pending.addLast(Entry(file, source, sinkFactory))
            set(file.id, DownloadStatus.Queued)
            if (runner == null) {
                runner = scope.launch { runLoop() }
            }
        }
    }

    fun cancel(id: Int) {
        synchronized(lock) {
            val e = pending.firstOrNull { it.file.id == id }
            if (e != null) {
                pending.remove(e)
                set(id, DownloadStatus.Cancelled)
            } else if (current?.file?.id == id) {
                current?.cancelled = true
                currentJob?.cancel()
            }
        }
    }

    fun cancelAll() {
        synchronized(lock) {
            for (e in pending) set(e.file.id, DownloadStatus.Cancelled)
            pending.clear()
            current?.cancelled = true
            currentJob?.cancel()
        }
    }

    // ------------------------------------------------------------------ worker

    private suspend fun runLoop() {
        while (true) {
            val (e, job) = synchronized(lock) {
                val next = pending.removeFirstOrNull()
                if (next == null) {
                    current = null
                    currentJob = null
                    runner = null
                    return
                }
                val j = scope.launch(start = CoroutineStart.LAZY) { process(next) }
                current = next
                currentJob = j
                next to j
            }
            job.start()
            job.join()
            synchronized(lock) {
                val stopped = job.isCancelled || e.cancelled
                if (later && !stopped) pending.addLast(e)
                later = false
                if (stopped) {
                    val st = _state.value[e.file.id]
                    if (st !is DownloadStatus.Done && st !is DownloadStatus.Failed) set(e.file.id, DownloadStatus.Cancelled)
                }
                current = null
                currentJob = null
            }
        }
    }

    /** The entry that has just ended its turn gets another one after the others. */
    private var later = false

    private suspend fun process(e: Entry) {
        val id = e.file.id
        var drops = 0
        var mismatches = 0
        while (true) {
            val a = reach(e) ?: when (awaitDevice(e)) {
                Wait.Back -> continue
                Wait.Over -> return fail(id, DownloadFail.PC_NOT_FOUND)
                Wait.Aside -> return stepAside(id)
            }
            val sink = try {
                HeldSink(GuardedSink(e.sinkFactory(e.file)))
            } catch (x: FerryException.NotEnoughSpace) {
                return fail(id, DownloadFail.NOT_ENOUGH_SPACE)
            } catch (x: Exception) {
                log("download ${e.said}: sink: $x")
                return fail(id, DownloadFail.CANT_SAVE)
            }
            set(id, DownloadStatus.Running(0, e.file.size))
            // Progress comes from the OkHttp thread, which may still run briefly after a cancel: once this attempt
            // is over ([live] false, set before any other status), its late progress calls change nothing.
            val live = AtomicBoolean(true)
            var lastProgress = Long.MIN_VALUE / 2
            try {
                try {
                    a.download(e.file.url, e.file.size, sink) { got ->
                        val now = clock.nowMs()
                        if (got == e.file.size || now - lastProgress >= progressEveryMs) {
                            lastProgress = now
                            _state.update { if (live.get()) it + (id to DownloadStatus.Running(got, e.file.size)) else it }
                        }
                    }
                } finally {
                    live.set(false)
                }
                // 2.2 (S2): every byte is in the closed, not yet committed sink; the PC's hash decides.
                set(id, DownloadStatus.Checking)
                val verdict = VerifiedDownload.verify(sink.sha256(), e.file.copy(name = e.said), { hashOf(a, e) },
                    hashLimitMs(e.file.size), hashRetryMs, log)
                when (verdict) {
                    Verdict.Ok ->
                        event("verify", arrayOf("dir" to "down", "result" to if (mismatches > 0) "retry_ok" else "ok", "size" to e.file.size))
                    // a PC without the hash endpoint (2.1, M223): kept unverified, as in 2.1
                    Verdict.Unverified -> log("download ${e.said}: not verified (the PC has no hash check)")
                    Verdict.Timeout -> {
                        sink.abort()
                        event("verify", arrayOf("dir" to "down", "result" to "failed", "size" to e.file.size, "why" to "timeout"))
                        return fail(id, DownloadFail.NOT_CHECKED)
                    }
                    Verdict.Changed -> {
                        sink.abort()
                        log("download ${e.said}: the file changed on the PC")
                        return fail(id, DownloadFail.CHANGED_ON_PC)
                    }
                    Verdict.Mismatch -> {
                        sink.abort()
                        event("verify", arrayOf("dir" to "down", "result" to "mismatch", "size" to e.file.size, "name" to e.label))
                        if (++mismatches >= 2) {
                            event("verify", arrayOf("dir" to "down", "result" to "failed", "size" to e.file.size, "name" to e.label))
                            return fail(id, DownloadFail.NOT_INTACT)
                        }
                        log("download ${e.said}: hash mismatch, downloading once more")
                        set(id, DownloadStatus.Queued)
                        continue // from zero, in a fresh sink
                    }
                }
                val name = sink.commitNow()
                set(id, DownloadStatus.Done(name, sink.openUri()))
                log("download ${e.said}: saved${if (e.label != null) " as $name" else ""}")
                return
            } catch (x: CancellationException) {
                sink.abort() // after the stream is closed [PB17]
                if (sink.committed) set(id, DownloadStatus.Done(sink.name ?: e.file.name, sink.openUri())) // finished first
                throw x
            } catch (x: FerryException) {
                sink.abort()
                log("download ${e.said}: $x")
                when (x) {
                    is FerryException.ConnectionLost, is FerryException.Timeout, is FerryException.Unreachable -> {
                        set(id, DownloadStatus.Queued)
                        if (reach(e) != null && ++drops >= maxNetFailures) return fail(id, DownloadFail.KEPT_DROPPING)
                        continue // from zero, in a fresh sink [H20]; not there any more: waited for above
                    }
                    // 2.3: Ferry was closed there, another device answers, or no room right now: wait, it is not a failure
                    is FerryException.Closed, is FerryException.WrongDevice, is FerryException.Busy -> {
                        set(id, DownloadStatus.Queued)
                        val refused = clock.nowMs() - (e.refusedSince ?: clock.nowMs().also { e.refusedSince = it })
                        if (refused >= waitLimitMs) return fail(id, DownloadFail.PC_NOT_FOUND)
                        if (refused >= stepAsideMs && othersWait(e)) return stepAside(id)
                        when (awaitDevice(e)) {
                            Wait.Back -> continue
                            Wait.Over -> return fail(id, DownloadFail.PC_NOT_FOUND)
                            Wait.Aside -> return stepAside(id)
                        }
                    }
                    is FerryException.Http -> return fail(id, if (x.code == 404) DownloadFail.GONE_FROM_PC else DownloadFail.PC_ERROR)
                    is FerryException.BadReply -> return fail(id, DownloadFail.CHANGED_ON_PC)
                    is FerryException.NotEnoughSpace -> return fail(id, DownloadFail.NOT_ENOUGH_SPACE)
                    is FerryException.SaveFailed -> return fail(id, DownloadFail.CANT_SAVE) // phone storage, not retried (B58)
                    else -> return fail(id, DownloadFail.PC_ERROR)
                }
            } catch (x: Exception) {
                sink.abort()
                log("download ${e.said}: $x")
                return fail(id, DownloadFail.CANT_SAVE)
            }
        }
    }

    private enum class Wait { Back, Over, Aside }

    private fun stepAside(id: Int) {
        log("download: its device is silent, the files of another one go first")
        synchronized(lock) { later = true }
        set(id, DownloadStatus.Queued)
    }

    /** Waits for the device of [e] (probe every 3 s, re-discover every 30 s); [Wait.Over] after [waitLimitMs] in all. */
    private suspend fun awaitDevice(e: Entry): Wait {
        _waiting.value = true
        try {
            val start = clock.nowMs()
            var lastRediscover = start
            log("download: waiting for ${Devices.short(e.device) ?: "the PC"}")
            while (true) {
                delay(probeEveryMs)
                val now = clock.nowMs()
                if (now - lastRediscover >= rediscoverEveryMs) {
                    lastRediscover = now
                    val f = try {
                        find(e.device)
                    } catch (x: CancellationException) {
                        throw x
                    } catch (x: Exception) {
                        null
                    }
                    if (f != null) synchronized(lock) { found[e.device.key] = f }
                }
                if (reach(e) != null) return Wait.Back.also { e.waitedMs = 0 }
                // R201: only after asking once more: a phone that slept through the wait may wake with the PC there.
                if (e.waitedMs + now - start >= waitLimitMs) return Wait.Over
                if (now - start >= stepAsideMs && othersWait(e)) return Wait.Aside.also { e.waitedMs += now - start }
            }
        } finally {
            _waiting.value = false
        }
    }

    private fun othersWait(e: Entry): Boolean = synchronized(lock) { pending.any { it.device.key != e.device.key } }

    /** The device of [e], if it answers right now: rule 0, asked before every attempt. Another one there is nobody. */
    private suspend fun reach(e: Entry): FerryApi? {
        for (a in listOfNotNull(api(e.device), synchronized(lock) { found[e.device.key] })) {
            val info = try {
                a.info()
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                continue
            }
            if (!Devices.fits(e.device, info.id, info.name, info.deviceType)) {
                log("download: another device answers at ${a.base}")
                continue
            }
            if (e.device.id == null) {
                e.device = DeviceKey.of(info.id, info.name)
                synchronized(lock) { found[e.device.key] = a }
            }
            return a
        }
        return null
    }

    private fun set(id: Int, st: DownloadStatus) = _state.update { it + (id to st) }

    private fun fail(id: Int, code: String) = set(id, DownloadStatus.Failed(code))

    /**
     * The PC's hash of the file of [e] (outbox or explorer); null = the PC can't say (2.1 PC, M223) or never will (the file is gone,
     * or the B224 file named `hash`): a 4xx or an unreadable answer is final, only network trouble is asked again.
     */
    private suspend fun hashOf(a: FerryApi, e: Entry): HashAnswer? = try {
        when (val src = e.source) {
            is Source.Outbox -> a.outboxHash(src.id ?: e.file.id, HashWait.ms(e.file.size))
            is Source.Fs -> a.fsHash(src.loc, HashWait.ms(e.file.size))
        }
    } catch (x: FerryException.Http) {
        throw NoHashAnswer("HTTP ${x.code}")
    } catch (x: FerryException.BadReply) {
        throw NoHashAnswer(x.toString())
    }

    /**
     * 2.2 (S2): hashes the bytes written into [inner] and holds its commit back: the `commit()` of the download's
     * [SinkWriter] only marks the bytes complete; [commitNow] commits after the hash check, [abort] discards.
     */
    internal class HeldSink(private val inner: GuardedSink) : DownloadSink {
        private var hashing: HashingStream? = null
        private var digest: String? = null
        @Volatile private var complete = false

        val committed: Boolean get() = inner.committed
        val name: String? get() = inner.name

        override fun open(): OutputStream = HashingStream(inner.open()).also { hashing = it }

        override fun commit(): String {
            complete = true
            return ""
        }

        /** SHA-256 hex of the complete body. */
        fun sha256(): String {
            check(complete) { "not complete" }
            return digest ?: checkNotNull(hashing).hex().also { digest = it }
        }

        fun commitNow(): String = inner.commit()

        override fun abort() = inner.abort()

        override fun openUri(): String = inner.openUri()
    }

    /**
     * Keeps the [DownloadSink] contract when a cancel races the OkHttp thread that is still writing: an abort
     * while the stream is open is held until that stream is closed [PB17]; abort is idempotent and also covers
     * a sink that was never opened; nothing is committed after an abort.
     */
    internal class GuardedSink(private val inner: DownloadSink) : DownloadSink {
        private var opened = false
        private var open = false
        private var abortPending = false
        private var done = false
        var name: String? = null
            private set
        val committed: Boolean get() = synchronized(this) { name != null }

        @Synchronized
        override fun open(): OutputStream {
            check(!opened && !done) { "sink already used" }
            val o = inner.open()
            opened = true
            open = true
            return object : OutputStream() {
                private var closed = false
                override fun write(b: Int) = o.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = o.write(b, off, len)
                override fun flush() = o.flush()
                override fun close() {
                    if (closed) return
                    closed = true
                    try {
                        o.close()
                    } finally {
                        closedNow()
                    }
                }
            }
        }

        @Synchronized
        private fun closedNow() {
            open = false
            if (abortPending) doAbort()
        }

        @Synchronized
        override fun commit(): String {
            check(!open) { "commit on an open stream" }
            if (done || abortPending) throw IOException("download was cancelled")
            val n = inner.commit()
            name = n
            done = true
            return n
        }

        @Synchronized
        override fun abort() {
            if (done) return
            if (open) abortPending = true else doAbort()
        }

        private fun doAbort() {
            done = true
            abortPending = false
            try {
                inner.abort()
            } catch (x: Exception) {
                // nothing more we can do
            }
        }

        override fun openUri(): String = inner.openUri()
    }
}
