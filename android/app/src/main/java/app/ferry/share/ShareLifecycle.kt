package app.ferry.share

import app.ferry.core.Limits23
import app.ferry.core.fs.Work

/**
 * 2.3 (B5, design §3.1): when the phone answers other devices. Pure; [now] = milliseconds that never go back. Any thread.
 *
 * - **Open** while Ferry is on the screen, and [CLOSING][Limits23.CLOSING_MS] longer, because Android's own pages stop the
 *   activity, too.
 * - **Closing:** new work is refused. What runs may finish: files of a batch that has sent one already, and loading by an
 *   address that is loading at that moment. **Off** a minute after the last of it; at once when nothing ran in that minute.
 */
class ShareLifecycle(private val now: () -> Long) {
    enum class Phase { Off, Open, Closing }

    /** Tests shorten them. */
    @Volatile var graceMs = Limits23.CLOSING_MS
    @Volatile var lastMs = Limits23.CLOSING_LAST_MS
    @Volatile var screenMs = Limits23.SCREEN_ON_MS

    private val lock = Any()
    private var phase = Phase.Off
    private var front = false
    private var leftAt = 0L

    /** Batches that have a file here, running or done; the oldest go. */
    private val batches = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 500
    }
    private val senders = HashSet<String>()
    private val reading = HashMap<String, Int>()
    private val lastRead = HashMap<String, Long>()
    /** While closing: who was loading when it began. */
    private var loaders: Set<String> = emptySet()

    private var requests = 0
    private var lastUse: Long? = null
    private var work = 0
    private var lastWork: Long? = null
    private var big = false
    private var lastBig: Long? = null

    /** Files that were still finished after Ferry had left the screen. */
    var finished = 0
        private set

    /** Something was going on when closing began. */
    var inUse = false
        private set

    /** Ferry is on the screen (and set up). */
    fun started() = synchronized(lock) {
        front = true
        if (phase != Phase.Open) {
            phase = Phase.Open
            loaders = emptySet()
        }
    }

    fun stopped() = synchronized(lock) {
        front = false
        leftAt = now()
    }

    val inFront: Boolean get() = synchronized(lock) { front }

    /** Moves on with the time; asked before every request and once a second. */
    fun step(): Phase = synchronized(lock) {
        val t = now()
        if (phase == Phase.Open && !front && t - leftAt >= graceMs) {
            phase = Phase.Closing
            loaders = reading.keys + lastRead.filterValues { t - it < STILL_LOADING_MS }.keys
            inUse = work > 0
            finished = 0
        }
        if (phase == Phase.Closing && work == 0 && lastWork.let { it == null || t - it >= lastMs }) {
            phase = Phase.Off
            batches.clear()
            senders.clear()
            lastRead.clear()
            loaders = emptySet()
        }
        phase
    }

    /** The one question before every request; false → 503 `closed`. True is followed by [ended]. [batch]: `id;number;count`. */
    fun allow(ip: String, what: Work, batch: String?): Boolean = synchronized(lock) {
        val id = batch?.substringBefore(';')
        val ok = when (step()) {
            Phase.Off -> false
            Phase.Open -> true
            Phase.Closing -> when (what) {
                Work.Upload -> id != null && id in batches
                Work.Read -> ip in loaders
                Work.Info -> ip in loaders || ip in senders // they look who answers before the next file
                Work.List -> false
            }
        }
        if (!ok || what == Work.Info) return ok
        requests++
        lastUse = now()
        if (what == Work.Upload) {
            if (id != null) batches[id] = Unit
            senders += ip
        }
        if (what == Work.Read) reading[ip] = (reading[ip] ?: 0) + 1
        if (what != Work.List) work++
        true
    }

    fun ended(ip: String, what: Work) {
        if (what == Work.Info) return
        synchronized(lock) {
            val t = now()
            requests--
            lastUse = t
            if (what == Work.List) return
            work--
            lastWork = t
            if (phase == Phase.Closing) finished++
            if (what != Work.Read) return
            lastRead[ip] = t
            val left = (reading[ip] ?: 1) - 1
            if (left > 0) reading[ip] = left else reading.remove(ip)
            if (big) lastBig = t
            if (reading.isEmpty()) big = false
        }
    }

    /** A file of [size] bytes goes out now. */
    fun sends(size: Long) {
        if (size > Limits23.SERVICE_FROM_BYTES) synchronized(lock) { big = true }
    }

    /** Files go out that need the service; a slideshow has short pauses. */
    val serving: Boolean get() = synchronized(lock) { big || lastBig.let { it != null && now() - it < PAUSE_MS } }

    /** H242: somebody uses the phone, so its screen stays on. */
    val screenOn: Boolean get() = synchronized(lock) {
        front && phase == Phase.Open && (requests > 0 || lastUse.let { it != null && now() - it < screenMs })
    }

    /** Nobody has asked for anything but `info` for [ms] (tests). */
    fun quietFor(ms: Long): Boolean = synchronized(lock) { requests == 0 && lastUse.let { it == null || now() - it >= ms } }

    companion object {
        const val PAUSE_MS = 10_000L
        /** Between two files of one Save the address loads nothing for a moment. */
        const val STILL_LOADING_MS = 3_000L
    }
}
