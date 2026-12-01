package app.ferry.queue

import app.ferry.core.queue.QueueItem
import java.io.InputStream

/** M25-C14: a copy is made only when the phone keeps 500 MB free after **all** items still to copy. */
object CopySpaceRule {
    const val MARGIN = 500L shl 20

    fun fits(freeBytes: Long, remainingTotal: Long): Boolean = freeBytes > remainingTotal + MARGIN
}

/** The file system the copier needs (a fake in `CopySpaceRuleTest`). Paths are relative to `files/`. */
interface CopyFs {
    fun freeBytes(): Long

    /** Opens the shared item ([QueueItem.ref] `uri:…`); throws when it can't be read. */
    fun open(item: QueueItem): InputStream

    /** Writes [src] to [path]; may throw after writing part of it. */
    fun write(path: String, src: InputStream)

    fun delete(path: String)

    /** A7 (CS9): a copy never overwrites another one. */
    fun exists(path: String): Boolean = false
}

/**
 * M1: when the engine enters WaitingForPc, shared items (`uri:` refs) are copied into `files/pending/` so the send
 * can resume after the sharing app's grant is gone. Returns the items with `copy:` refs, or `share_again` for those
 * that did not fit (that one and all after it, C14) or failed (a half-written copy is deleted).
 */
class PendingCopier(private val fs: CopyFs, private val log: (String) -> Unit = {}) {
    fun copyAll(batch: String, items: List<QueueItem>): List<QueueItem> {
        var remaining = items.filter { needsCopy(it) }.sumOf { it.size }
        var full = false
        return items.mapIndexed { i, it ->
            if (!needsCopy(it)) return@mapIndexed it
            if (!full && !CopySpaceRule.fits(fs.freeBytes(), remaining)) {
                full = true
                log("copy: not enough space for $remaining bytes still to copy")
            }
            if (full) return@mapIndexed it.copy(state = QueueItem.SHARE_AGAIN)
            val path = freePath("${SendQueueStore.PENDING}/$batch-$i", safe(it.name))
            try {
                fs.open(it).use { s -> fs.write(path, s) }
                remaining -= it.size
                it.copy(ref = QueueItem.COPY + path)
            } catch (e: Exception) {
                log("copy ${it.name} failed: $e")
                fs.delete(path) // a half-written copy is never left behind
                remaining -= it.size
                it.copy(state = QueueItem.SHARE_AGAIN)
            }
        }
    }

    /** CS9: a merged queue can repeat batch + index + name; then `-2`, `-3`, … is added. */
    private fun freePath(stem: String, name: String): String {
        var path = "$stem-$name"
        var n = 2
        while (fs.exists(path)) path = "$stem-${n++}-$name"
        return path
    }

    private fun needsCopy(it: QueueItem) = it.state == QueueItem.TODO && it.ref.startsWith(QueueItem.URI)

    private fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80)
}
