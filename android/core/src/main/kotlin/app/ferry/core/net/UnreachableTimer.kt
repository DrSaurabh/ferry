package app.ferry.core.net

/** What a screen shows about a device after a probe (B19, design §6.3). */
enum class Reach { Looking, Reachable, NotFound }

/**
 * B19 (design §6.3, H131): "PC not found" / "TV not found" only after the device stayed unreachable for [limitMs]
 * **continuously** — every probe in that window failed. Until then [Reach.Looking] (a quiet "Looking for <PC>…").
 * A single missed probe never changes the screen; one answer ends the streak. Plain state, no threads: the caller
 * probes and asks. [clock] is elapsed milliseconds (fake in tests).
 */
class UnreachableTimer(private val clock: () -> Long, limitMs: Long = LIMIT_MS) {
    /** The window; a debug build may shorten it (`UNREACHABLE_S`, CP223). */
    @Volatile var limitMs: Long = limitMs
    /** When the current run of failed probes began, or null (the last probe answered, or none yet). */
    @Volatile var failingSince: Long? = null
        private set

    /** Records one probe's outcome and says what to show now. */
    @Synchronized
    fun probe(ok: Boolean): Reach {
        if (ok) {
            failingSince = null
            return Reach.Reachable
        }
        val now = clock()
        val since = failingSince ?: now.also { failingSince = it }
        return if (now - since >= limitMs) Reach.NotFound else Reach.Looking
    }

    /** Failing, and the window is over: the next failed probe shows "not found" (callers probe again now). */
    fun windowOver(): Boolean = failingSince?.let { clock() - it >= limitMs } ?: false

    /** Whole seconds the device has been unreachable (0 when it answers); the `not_found unreachable_s=` field. */
    fun unreachableS(): Long = failingSince?.let { (clock() - it) / 1000 } ?: 0

    /** Forget the streak (another device is chosen). */
    @Synchronized
    fun reset() {
        failingSince = null
    }

    companion object {
        const val LIMIT_MS = 10_000L
    }
}
