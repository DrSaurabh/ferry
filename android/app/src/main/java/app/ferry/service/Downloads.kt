package app.ferry.service

import app.ferry.AppGraph
import app.ferry.core.SystemClock
import app.ferry.core.device.DeviceKey
import app.ferry.core.download.DownloadQueue
import app.ferry.core.download.DownloadSink
import app.ferry.core.download.DownloadStatus
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsSaveItem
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
 * [DownloadQueue] (exact length, fresh entry after a drop, no resume [H20]). 2.3 (rule 0): each one belongs to the device
 * that was shown when it was tapped.
 */
class Downloads(
    api: (DeviceKey) -> FerryApi?,
    find: suspend (DeviceKey) -> FerryApi?,
    private val sinkFor: (OutFile) -> DownloadSink,
    log: (String) -> Unit,
    /** 2.2 Save to phone (design §4.2): the gallery for photos/videos, Downloads otherwise. */
    private val fsSinkFor: (OutFile) -> DownloadSink = sinkFor,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = DownloadQueue(scope, api, find, SystemClock, log = log, event = { name, kv -> AppGraph.event(name, *kv) })

    /** Status per row id: [outId] for a file of an outbox, [fsId] for one of the explorer. */
    val state: StateFlow<Map<Int, DownloadStatus>> = queue.state
    val waitingForPc: StateFlow<Boolean> = queue.waitingForPc

    /** Whose file is being loaded or waited for now ("Waiting for <its name>…"). */
    val device: DeviceKey? get() = queue.device

    /** The files of the downloads started in this process, by id (names and sizes for the notification). */
    private val files = ConcurrentHashMap<Int, OutFile>()

    /** Queued or running downloads (checked without suspending; `enqueue` publishes Queued at once). */
    val busy: Boolean get() = state.value.values.any { it is DownloadStatus.Queued || it is DownloadStatus.Running || it is DownloadStatus.Checking }

    fun enqueue(list: List<OutFile>, from: DeviceKey) {
        for (o in list) {
            val f = o.copy(id = outId(from, o.id))
            files[f.id] = f
            queue.enqueue(f, DownloadQueue.Source.Outbox(from, o.id), sinkFor)
        }
    }

    /**
     * 2.2 Save to phone from the PC explorer (Ph27a, design §4.2): each file is hashed while written and checked
     * with `fs/hash` before it is kept (S2). Ids come from [fsId].
     */
    fun enqueueFs(list: List<FsSaveItem>) {
        for ((f, device, loc, other) in list) {
            files[f.id] = f
            locs[f.id] = loc
            if (other) others[f.id] = device.name
            reported.remove(f.id)
            queue.enqueue(f, DownloadQueue.Source.Fs(device, loc, quiet = other), fsSinkFor)
        }
    }

    private val locs = ConcurrentHashMap<Int, FsLoc>()
    private val others = ConcurrentHashMap<Int, String>()

    /** The name of the phone or TV this file comes from; null = a PC. */
    fun other(id: Int): String? = others[id]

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
        /** The row of file [id] of a PC's outbox: every PC numbers its files from 1 (CS301). Below [fsId]'s ids, never negative. */
        fun outId(pc: DeviceKey, id: Int): Int = (31 * pc.key.hashCode() + id) and 0x3fffffff

        /**
         * A Save-to-phone download's id: stable per device and place there (the same file keeps its row) and positive (a
         * negative id means "cancel all" to `TransferService`), above the ids of [outId].
         */
        fun fsId(device: DeviceKey, loc: FsLoc): Int = ((31 * device.key.hashCode() + loc.hashCode()) and 0x3fffffff) or 0x40000000
    }

    fun cancel(id: Int) = queue.cancel(id)
    fun cancelAll() = queue.cancelAll()
}
