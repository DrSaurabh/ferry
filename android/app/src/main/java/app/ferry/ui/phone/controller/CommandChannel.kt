package app.ferry.ui.phone.controller

import app.ferry.core.cast.ControlV3
import app.ferry.core.model.ControlRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * CS12 (design §5.2.3; `CommandChannelTest`, `ConflateTest`): every control request goes through **one serial
 * channel** — one request in flight, in the order given. Continuous values (absolute zoom, absolute volume, scrub
 * moves) go to a **latest slot** per action instead ([sendLatest]): only the newest value is kept, sent when the
 * channel is free and at most every [intervalMs] per action (zoom/volume ≤ 10/s, scrub ≤ 5/s). A discrete request
 * ([send]) first queues the slot values waiting before it, so a drag's last value is never overtaken by what follows.
 * [deliver] failures are the caller's to log; the channel goes on with the next request.
 */
class CommandChannel(
    scope: CoroutineScope,
    private val now: () -> Long,
    private val deliver: suspend (ControlRequest) -> Unit,
) {
    private val lock = Any()
    private val queue = ArrayDeque<ControlRequest>()
    private val latest = LinkedHashMap<String, ControlRequest>()
    private val nextAt = HashMap<String, Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch { run() }
    }

    fun send(c: ControlRequest) {
        synchronized(lock) {
            queue.addAll(latest.values)
            latest.clear()
            queue.addLast(c)
        }
        wake.trySend(Unit)
    }

    fun sendLatest(c: ControlRequest) {
        synchronized(lock) { latest[c.action] = c }
        wake.trySend(Unit)
    }

    private suspend fun run() {
        while (true) {
            val (c, waitMs) = next()
            if (c != null) {
                try {
                    deliver(c)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // the caller's deliver logs; the channel goes on
                }
                continue
            }
            if (waitMs != null) withTimeoutOrNull(waitMs) { wake.receive() } else wake.receive()
        }
    }

    /** The next request to send now, or how long to wait for the next slot value (null = until woken). */
    private fun next(): Pair<ControlRequest?, Long?> = synchronized(lock) {
        queue.removeFirstOrNull()?.let { return it to null }
        val t = now()
        var wait: Long? = null
        for ((k, c) in latest) {
            val at = nextAt[k] ?: 0L
            if (at <= t) {
                latest.remove(k)
                nextAt[k] = t + intervalMs(k)
                return c to null
            }
            wait = minOf(wait ?: Long.MAX_VALUE, at - t)
        }
        null to wait
    }

    companion object {
        const val LEVEL_INTERVAL_MS = 100L
        const val SCRUB_INTERVAL_MS = 200L
        fun intervalMs(action: String): Long = if (action == ControlV3.SCRUB) SCRUB_INTERVAL_MS else LEVEL_INTERVAL_MS
    }
}
