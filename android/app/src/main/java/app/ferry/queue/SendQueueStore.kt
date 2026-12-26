package app.ferry.queue

import app.ferry.core.queue.QueueFiles
import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueueRead
import app.ferry.core.queue.SendQueue
import app.ferry.core.queue.SendQueueCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** Cancels the periodic check (`ResumeScheduler.cancel`); an interface so the JVM test passes a fake [PO2]. */
fun interface ChecksCanceller {
    fun cancel()
}

/**
 * One queue file + its `files/pending/` copies (plan §2.6, design M1, M5, PO2). Pure Kotlin over
 * `java.io.File` (`SendQueueStoreTest`).
 *
 * - [write] is atomic: the text goes to `send-queue.json.tmp`, then a rename replaces the old file, so a crash while
 *   writing leaves the old queue intact.
 * - An unknown `schema` (or unreadable JSON) → the file is renamed `send-queue.bad.json`, logged, never a crash.
 * - A copy is deleted only after the PC answered saved/already-there ([finished] with `delivered`) or on Cancel
 *   ([delete]); [delete] (done, cancel, finished in the foreground) also cancels the periodic check [PO2].
 * - 2.3 (rule 0): one store per queue file ([SendQueues]); it deletes only copies its own file has named.
 */
class SendQueueStore(
    private val dir: File,
    private val checks: ChecksCanceller,
    private val log: (String) -> Unit = {},
    /** Writes the tmp file (a test injects a crash here). */
    private val writeText: (File, String) -> Unit = { f, t -> f.writeText(t) },
    /** 2.3: `send-queue-<key>.json`; the default is 2.2's file. */
    name: String = NAME,
    private val onChange: (SendQueue?) -> Unit = {},
) {
    val file = File(dir, name)
    val pendingDir = File(dir, PENDING)
    private val tmp = File(dir, "$name.tmp")
    private val bad = File(dir, name.removeSuffix(".json") + ".bad.json")
    /** Copies this file has named since its run began: only these go with it. */
    private val mine = HashSet<String>()
    private val _queue = MutableStateFlow<SendQueue?>(null)

    /** The queue as last read or written (Home's waiting banner). */
    val queue: StateFlow<SendQueue?> = _queue

    private fun set(q: SendQueue?) {
        q?.items?.forEach { i -> i.copyPath?.let { mine += it } }
        _queue.value = q
        onChange(q)
    }

    /** Reads the file (null = none or bad); refreshes [queue]. */
    @Synchronized
    fun read(): SendQueue? {
        if (!file.exists()) {
            set(null)
            return null
        }
        val text = try {
            file.readText()
        } catch (e: Exception) {
            log("queue read failed: $e")
            set(null)
            return null
        }
        return when (val r = SendQueueCodec.decode(text)) {
            is QueueRead.Ok -> r.queue.also { set(it) }
            is QueueRead.BadSchema -> {
                log("queue file unusable (${r.why}): renamed ${bad.name}")
                bad.delete()
                if (!file.renameTo(bad)) file.delete()
                set(null)
                null
            }
        }
    }

    /** Atomic write (tmp + rename). False = not written (the old file, if any, is unchanged). */
    @Synchronized
    fun write(q: SendQueue): Boolean {
        return try {
            dir.mkdirs()
            writeText(tmp, SendQueueCodec.encode(q))
            if (!tmp.renameTo(file)) {
                // renameTo over an existing file works on Android/Linux; this is only the fallback.
                file.delete()
                if (!tmp.renameTo(file)) throw java.io.IOException("rename ${tmp.name} failed")
            }
            set(q)
            true
        } catch (e: Exception) {
            log("queue write failed: $e")
            tmp.delete()
            false
        }
    }

    /**
     * An item has ended: it leaves the queue; its copy is deleted only when [delivered] (saved / already on the PC).
     * The last item leaving does not delete the file: the caller decides with [delete].
     */
    @Synchronized
    fun finished(item: QueueItem, delivered: Boolean) {
        val q = _queue.value ?: read() ?: return
        if (delivered) deleteCopy(item)
        write(q.copy(items = q.items.filter { it.ref != item.ref }))
    }

    /**
     * Send done / cancelled / finished in the foreground: file, copies and the periodic check go [PO2]. A7 (CO14):
     * [keep] = copies (paths relative to `files/`) that rows offering Retry / Send anyway still need.
     */
    @Synchronized
    fun delete(why: String, keep: Set<String> = emptySet()) {
        val had = file.exists()
        if (had && mine.isEmpty()) read()
        file.delete()
        tmp.delete()
        for (p in mine) if (p !in keep) File(dir, p).delete()
        mine.clear() // the kept ones belong to the run now (its Done deletes them)
        set(null)
        if (had) log("queue deleted: $why" + if (keep.isEmpty()) "" else " (${keep.size} copies kept for Retry)")
        checks.cancel()
    }

    /** A7 (CS10): only the file goes (nothing left to send); copies and the periodic check are left to [delete]. */
    @Synchronized
    fun clearFile(why: String) {
        if (file.delete()) log("queue file removed: $why")
        tmp.delete()
        set(null)
    }

    /** 2.3: the run is over, the file waits on: from now on it answers only for the copies it names. */
    @Synchronized
    fun release() {
        mine.clear()
        _queue.value?.items?.forEach { i -> i.copyPath?.let { mine += it } }
    }

    /**
     * A7 re-check R1: copies no queue row names any more (kept for a Retry that never came, or left by a process that
     * died) are deleted. Call only when no send runs in this process (app start). Returns how many went.
     * A7fix2 check N1: a queue file that exists but cannot be read (I/O error or bad schema) means we do not know
     * which copies are needed, so nothing is deleted this time.
     * 2.3: the copies of **all** queue files count, 2.2's too.
     */
    @Synchronized
    fun sweepOrphans(): Int {
        val named = HashSet<String>()
        for (f in dir.listFiles().orEmpty().filter { it.name == NAME || QueueFiles.keyOfFile(it.name) != null }) {
            val q = if (f.name == file.name) read() else SendQueueStore(dir, {}, log, name = f.name).read()
            if (q == null) {
                log("pending: sweep skipped (queue file unreadable)")
                return 0
            }
            q.items.mapNotNullTo(named) { it.copyPath }
        }
        var n = 0
        pendingDir.listFiles()?.forEach { if ("$PENDING/${it.name}" !in named && it.delete()) n++ }
        if (n > 0) log("pending: $n leftover copies deleted")
        return n
    }

    fun deleteCopy(item: QueueItem) {
        val p = item.copyPath ?: return
        synchronized(this) { mine -= p }
        File(dir, p).delete()
    }

    companion object {
        const val NAME = QueueFiles.OLD
        const val BAD = "send-queue.bad.json"
        const val PENDING = "pending"
    }
}
