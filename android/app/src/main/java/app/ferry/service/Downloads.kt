package app.ferry.service

import app.ferry.AppGraph
import app.ferry.core.SystemClock
import app.ferry.core.download.DownloadQueue
import app.ferry.core.download.DownloadSink
import app.ferry.core.download.DownloadStatus
import app.ferry.core.fs.FsLoc
import app.ferry.core.model.OutFile
import app.ferry.core.net.FerryApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * The process-wide outbox download queue (`AppGraph.downloads`, design §4.5, plan §4.4), driven by `TransferService`
 * (`ACTION_DOWNLOAD`), shown by the From PC screen. One file at a time; the queue's rules are `:core`'s
 * [DownloadQueue] (exact length, fresh entry after a drop, no resume [H20]).
 */
class Downloads(
    api: () -> FerryApi?,
    waitForPc: suspend () -> FerryApi?,
    private val sinkFor: (OutFile) -> DownloadSink,
    log: (String) -> Unit,
    /** 2.2 Save to phone (design §4.2): the gallery for photos/videos, Downloads otherwise. */
    private val fsSinkFor: (OutFile) -> DownloadSink = sinkFor,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = DownloadQueue(scope, api, waitForPc, SystemClock, log = log, event = { name, kv -> AppGraph.event(name, *kv) })

    /** Status per outbox id (the last download of that id). */
    val state: StateFlow<Map<Int, DownloadStatus>> = queue.state
    val waitingForPc: StateFlow<Boolean> = queue.waitingForPc

    /** The files of the downloads started in this process, by id (names and sizes for the notification). */
    private val files = ConcurrentHashMap<Int, OutFile>()

    /** Queued or running downloads (checked without suspending; `enqueue` publishes Queued at once). */
    val busy: Boolean get() = state.value.values.any { it is DownloadStatus.Queued || it is DownloadStatus.Running || it is DownloadStatus.Checking }

    fun enqueue(list: List<OutFile>) {
        for (f in list) {
            files[f.id] = f
            queue.enqueue(f, sinkFor)
        }
    }

    /**
     * 2.2 Save to phone from the PC explorer (Ph27a, design §4.2): each file is hashed while written and checked
     * with `fs/hash` before it is kept (S2). Ids come from [fsId].
     */
    fun enqueueFs(list: List<Pair<OutFile, FsLoc>>) {
        for ((f, loc) in list) {
            files[f.id] = f
            locs[f.id] = loc
            reported.remove(f.id)
            queue.enqueue(f, DownloadQueue.Source.Fs(loc), fsSinkFor)
        }
    }

    private val locs = ConcurrentHashMap<Int, FsLoc>()

    /** The last status written as `fs.save` per id (one line per finished Save to phone, B20). */
    private val reported = ConcurrentHashMap<Int, DownloadStatus>()

    init {
        scope.launch {
            queue.state.collect { m ->
                for ((id, st) in m) {
                    if (!locs.containsKey(id)) continue
                    val result = when (st) {
                        is DownloadStatus.Done -> "ok"
                        is DownloadStatus.Failed -> st.message
                        DownloadStatus.Cancelled -> "cancelled"
                        else -> continue
                    }
                    if (reported.put(id, st) == st) continue
                    val f = files[id]
                    AppGraph.event("fs.save", "kind" to f?.kind, "size" to f?.size, "result" to result,
                        "verified" to if (st is DownloadStatus.Done) "yes" else "no")
                }
            }
        }
    }

    /** The explorer location of a Save-to-phone download (null for outbox files). */
    fun loc(id: Int): FsLoc? = locs[id]

    fun file(id: Int): OutFile? = files[id]

    companion object {
        /**
         * A Save-to-phone download's id: stable per PC location (the same file keeps its row) and positive (a
         * negative id means "cancel all" to `TransferService`), above the outbox's small ids.
         */
        fun fsId(loc: FsLoc): Int = (loc.hashCode() and 0x3fffffff) or 0x40000000
    }

    fun cancel(id: Int) = queue.cancel(id)
    fun cancelAll() = queue.cancelAll()
}
