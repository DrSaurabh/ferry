package app.ferry.queue

import app.ferry.core.device.DeviceKey
import app.ferry.core.queue.QueueFiles
import app.ferry.core.queue.SendQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/**
 * 2.3 (rule 0, design §1.7): the waiting sends, **one file per PC** (`files/send-queue-<key>.json`), so that what waits for one
 * PC can never go to another. Pure Kotlin over `java.io.File` (`SendQueuesTest`). Keys here are [QueueFiles.fileKey]s.
 */
class SendQueues(
    private val dir: File,
    val waits: QueueWaits,
    /** A file is gone (sent, cancelled); `left` = files that still wait. The app then ends the periodic check at 0 [PO2]. */
    private val onGone: (left: Int) -> Unit,
    private val log: (String) -> Unit = {},
) {
    private val stores = HashMap<String, SendQueueStore>()
    private val _queues = MutableStateFlow<Map<String, SendQueue>>(emptyMap())

    /** What waits, by file key, as last read or written (the banner has a line for each). */
    val queues: StateFlow<Map<String, SendQueue>> = _queues

    fun store(key: DeviceKey): SendQueueStore = store(QueueFiles.fileKey(key))

    fun store(fileKey: String): SendQueueStore = synchronized(stores) {
        stores.getOrPut(fileKey) {
            SendQueueStore(dir, {
                waits.forget(fileKey)
                onGone(files().size)
            }, log, name = QueueFiles.fileName(fileKey), onChange = { q -> _queues.update { if (q == null) it - fileKey else it + (fileKey to q) } })
        }
    }

    private fun files(): List<String> = dir.list().orEmpty().mapNotNull(QueueFiles::keyOfFile).sorted()

    /** Every queue file, read now, the oldest first. */
    fun read(): Map<String, SendQueue> = files().mapNotNull { k -> store(k).read()?.let { k to it } }.sortedBy { it.second.createdMs }.toMap()

    /**
     * At every start, before anything is sent: 2.2's one file becomes the file of its PC, by the PC's **name** only, never by
     * its last address. The new file is written and read back before the old one goes; a process that ended in between leaves
     * both, with the same batch: then the old one just goes. [nobody] = the words 2.2 wrote when it knew no PC's name.
     */
    fun takeOver(nobody: String, waitingSince: Long) {
        val old = SendQueueStore(dir, {}, log)
        old.read()?.let { q ->
            val key = DeviceKey(null, app.ferry.core.device.DeviceName.clean(if (q.pc.name == nobody) "" else q.pc.name))
            val file = QueueFiles.fileKey(key)
            val to = store(file)
            val there = to.read()
            val all = when {
                there == null -> q.copy(pc = q.pc.copy(id = null, name = key.name))
                there.batch == q.batch && there.createdMs == q.createdMs -> there
                else -> there.copy(items = there.items + q.items.filter { i -> there.items.none { it.ref == i.ref && it.name == i.name } })
            }
            if (all !== there && !(to.write(all) && to.read() == all)) {
                log("2.2 queue not taken over: it stays for the next start")
                return
            }
            if (waitingSince > 0) waits.arm(file, waitingSince)
            old.clearFile("taken over as ${QueueFiles.fileName(file)} (${all.items.size} items)")
        }
        dropDoubles()
    }

    /** A queue that was moving from its PC's name to the id when the process ended: the same batch twice, the one by name goes. */
    private fun dropDoubles() {
        val all = read()
        for ((k, q) in all) {
            if (QueueFiles.byName(k) && all.any { (o, p) -> o != k && p.batch == q.batch && p.createdMs == q.createdMs && !QueueFiles.byName(o) }) {
                store(k).clearFile("already under the PC's id")
                waits.forget(k)
            }
        }
    }

    /** Copies that no queue names any more. Only at the start, while nothing is sent. */
    fun sweepOrphans(): Int = SendQueueStore(dir, {}, log).sweepOrphans()

    /** Tests: a clean start. */
    fun deleteAll(why: String) {
        SendQueueStore(dir, {}, log).delete(why)
        for (k in files()) store(k).delete(why)
        File(dir, SendQueueStore.PENDING).listFiles()?.forEach { it.delete() }
        onGone(0)
    }
}

/** Since when each queue waits, and whether its checks have stopped after three days (C12): counted per queue. Pure. */
class QueueWaits(private val load: () -> String?, private val save: (String?) -> Unit) {
    private fun map(): Map<String, Long> = load().orEmpty().split(',').mapNotNull { p ->
        val (k, v) = p.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
        v.toLongOrNull()?.let { k to it }
    }.toMap()

    private fun put(m: Map<String, Long>) = save(m.entries.joinToString(",") { "${it.key}=${it.value}" }.ifEmpty { null })

    /** 0 = its count hasn't begun. */
    @Synchronized fun since(key: String): Long = Math.abs(map()[key] ?: 0L)

    @Synchronized fun stopped(key: String): Boolean = (map()[key] ?: 0L) < 0

    /** Counts from [now] unless it counts already. */
    @Synchronized fun arm(key: String, now: Long) {
        if ((map()[key] ?: 0L) <= 0) put(map() + (key to now))
    }

    @Synchronized fun stop(key: String) = map().let { m -> m[key]?.let { put(m + (key to -Math.abs(it))) } ?: Unit }

    @Synchronized fun forget(key: String) = map().let { m -> if (key in m) put(m - key) }

    @Synchronized fun move(from: String, to: String) = map().let { m -> m[from]?.let { v -> put(m - from + (to to (m[to] ?: v))) } ?: Unit }
}
