package app.ferry.queue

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
 * `files/send-queue.json` + the `files/pending/` copies (plan §2.6, design M1, M5, PO2). Pure Kotlin over
 * `java.io.File` (`SendQueueStoreTest`).
 *
 * - [write] is atomic: the text goes to `send-queue.json.tmp`, then a rename replaces the old file, so a crash while
 *   writing leaves the old queue intact.
 * - An unknown `schema` (or unreadable JSON) → the file is renamed `send-queue.bad.json`, logged, never a crash.
 * - A copy is deleted only after the PC answered saved/already-there ([finished] with `delivered`) or on Cancel
 *   ([delete]); [delete] (done, cancel, finished in the foreground) also cancels the periodic check [PO2].
 */
class SendQueueStore(
    private val dir: File,
    private val checks: ChecksCanceller,
    private val log: (String) -> Unit = {},
    /** Writes the tmp file (a test injects a crash here). */
    private val writeText: (File, String) -> Unit = { f, t -> f.writeText(t) },
) {
    val file = File(dir, NAME)
    val pendingDir = File(dir, PENDING)
    private val tmp = File(dir, "$NAME.tmp")
    private val bad = File(dir, BAD)
    private val _queue = MutableStateFlow<SendQueue?>(null)

    /** The queue as last read or written (Home's waiting banner). */
    val queue: StateFlow<SendQueue?> = _queue

    /** Reads the file (null = none or bad); refreshes [queue]. */
    @Synchronized
    fun read(): SendQueue? {
        if (!file.exists()) {
            _queue.value = null
            return null
        }
        val text = try {
            file.readText()
        } catch (e: Exception) {
            log("queue read failed: $e")
            _queue.value = null
            return null
        }
        return when (val r = SendQueueCodec.decode(text)) {
            is QueueRead.Ok -> r.queue.also { _queue.value = it }
            is QueueRead.BadSchema -> {
                log("queue file unusable (${r.why}): renamed ${bad.name}")
                bad.delete()
                if (!file.renameTo(bad)) file.delete()
                _queue.value = null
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
            _queue.value = q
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
        file.delete()
        tmp.delete()
        pendingDir.listFiles()?.forEach { if ("$PENDING/${it.name}" !in keep) it.delete() }
        _queue.value = null
        if (had) log("queue deleted: $why" + if (keep.isEmpty()) "" else " (${keep.size} copies kept for Retry)")
        checks.cancel()
    }

    /** A7 (CS10): only the file goes (nothing left to send); copies and the periodic check are left to [delete]. */
    @Synchronized
    fun clearFile(why: String) {
        if (file.delete()) log("queue file removed: $why")
        tmp.delete()
        _queue.value = null
    }

    /**
     * A7 re-check R1: copies no queue row names any more (kept for a Retry that never came, or left by a process that
     * died) are deleted. Call only when no send runs in this process (app start). Returns how many went.
     * A7fix2 check N1: a queue file that exists but cannot be read (I/O error or bad schema) means we do not know
     * which copies are needed, so nothing is deleted this time.
     */
    @Synchronized
    fun sweepOrphans(): Int {
        val existed = file.exists()
        val q = read()
        if (q == null && existed) {
            log("pending: sweep skipped (queue file unreadable)")
            return 0
        }
        val named = q?.items?.mapNotNull { it.copyPath }?.toSet() ?: emptySet()
        var n = 0
        pendingDir.listFiles()?.forEach { if ("$PENDING/${it.name}" !in named && it.delete()) n++ }
        if (n > 0) log("pending: $n leftover copies deleted")
        return n
    }

    fun deleteCopy(item: QueueItem) {
        val p = item.copyPath ?: return
        File(dir, p).delete()
    }

    companion object {
        const val NAME = "send-queue.json"
        const val BAD = "send-queue.bad.json"
        const val PENDING = "pending"
    }
}
