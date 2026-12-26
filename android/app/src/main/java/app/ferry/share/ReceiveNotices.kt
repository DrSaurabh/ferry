package app.ferry.share

import app.ferry.core.fs.RecvEvent
import app.ferry.core.fs.IncomingFile
import java.util.IdentityHashMap

/**
 * 2.3 (design §3.2 Notice): what the bar and the notification say, one line per sender: "Receiving from … 3 of 12", then
 * "12 files from …" until it was seen. Pure; [now] = milliseconds that never go back. Any thread.
 */
class ReceiveNotices(private val now: () -> Long) {
    /** [from] = the sender's name ("" = unknown). [total] 0 = the sender doesn't say how many. */
    data class Notice(val from: String, val type: String, val receiving: Boolean, val current: Int, val total: Int, val arrived: Int)

    /** A sender has stopped, for the log and the notification; [files] and [ms] of this stretch only. */
    class Ended(val notice: Notice, val files: Int, val ms: Long, val datesKept: Boolean)

    private class Batch(var count: Int) {
        val done = HashSet<Int>()
        var stretch = 0
    }

    private class Sender(val from: String, var type: String) {
        val batches = object : LinkedHashMap<String, Batch>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Batch>?) = size > 50
        }
        val running = IdentityHashMap<IncomingFile, Unit>()
        var receiving = false
        var stretch = 0
        var startedAt = 0L
        var lastAt = 0L
        var arrived = 0
        /** Of [arrived]: those he knows of already. */
        var seen = 0
        var before = 0
        var datesKept = true
    }

    private val lock = Any()
    private val senders = LinkedHashMap<String, Sender>()

    /** True when this file begins a stretch: it was quiet before. */
    fun recv(e: RecvEvent): Boolean = synchronized(lock) {
        val m = e.file
        val s = senders.getOrPut(m.fromName) { Sender(m.fromName, m.fromType) }
        s.type = m.fromType
        s.lastAt = now()
        val begins = !s.receiving
        if (begins) {
            s.receiving = true
            s.stretch++
            s.startedAt = s.lastAt
            s.before = s.arrived
            s.datesKept = true
        }
        val parts = m.batch?.split(';')
        val b = if (parts == null) null else s.batches.getOrPut(parts[0]) { Batch(0) }.also {
            it.count = parts[2].toInt()
            it.stretch = s.stretch
        }
        val placed = e.placed
        if (placed == null && e.error == null) {
            s.running[m] = Unit
        } else {
            s.running.remove(m)
            // the same file once more (its answer got lost) counts once
            if (placed != null && (b == null || b.done.add(parts!![1].toInt()))) s.arrived++
            if (placed != null && !placed.dateKept) s.datesKept = false
        }
        begins
    }

    /** Once a second. A sender that is silent for [quietMs] in the middle of its files has stopped, too. */
    fun step(quietMs: Long): List<Ended> = synchronized(lock) {
        val out = ArrayList<Ended>()
        for (s in senders.values.toList()) {
            if (!s.receiving || s.running.isNotEmpty()) continue
            val open = s.batches.values.any { it.stretch == s.stretch && it.done.size < it.count }
            if (now() - s.lastAt < (if (open) quietMs else BETWEEN_MS)) continue
            s.receiving = false
            out += Ended(notice(s), s.arrived - s.before, s.lastAt - s.startedAt, s.datesKept)
        }
        out
    }

    private fun notice(s: Sender): Notice {
        val mine = s.batches.values.filter { it.stretch == s.stretch }
        val total = mine.sumOf { it.count }
        return Notice(s.from, s.type, s.receiving, minOf(mine.sumOf { it.done.size } + 1, maxOf(total, 1)), total, s.arrived - s.seen)
    }

    val receiving: Boolean get() = synchronized(lock) { senders.values.any { it.receiving } }

    /** Newest last. */
    fun list(): List<Notice> = synchronized(lock) {
        senders.values.sortedBy { it.lastAt }.map(::notice).filter { it.receiving || it.arrived > 0 }
    }

    /** He has seen what arrived: the finished lines go. */
    fun seen(from: String? = null) = synchronized(lock) {
        for (s in senders.values) if (!s.receiving && (from == null || from == s.from)) s.seen = s.arrived
    }

    companion object {
        const val QUIET_MS = 10_000L
        /** All files of a batch are there; another file may follow at once. */
        const val BETWEEN_MS = 1_500L
    }
}
