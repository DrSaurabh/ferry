package app.ferry.cast

import app.ferry.core.model.TvStateV2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException

/** Who asks the TV for its state (M17, M25-C9, CP130). */
enum class PollOwner { None, Service, Controller }

/**
 * The one TV poller rule (M17, M25-C9, CP130): `CastService` owns the polling while a phone cast runs; otherwise the
 * controller's view model while the controller is visible; nothing polls when neither. 1 s while the controller is
 * visible, 10 s while hidden. Pure Kotlin (`TvPollerTest`).
 */
object TvPollRule {
    const val VISIBLE_MS = 1_000L
    const val HIDDEN_MS = 10_000L

    fun owner(castRunning: Boolean, controllerVisible: Boolean): PollOwner = when {
        castRunning -> PollOwner.Service
        controllerVisible -> PollOwner.Controller
        else -> PollOwner.None
    }

    /** The wait between two state requests, or null = no polling. */
    fun intervalMs(castRunning: Boolean, controllerVisible: Boolean): Long? = when (owner(castRunning, controllerVisible)) {
        PollOwner.None -> null
        else -> if (controllerVisible) VISIBLE_MS else HIDDEN_MS
    }
}

/**
 * One polling loop over `GET /api/v1/state` (v2): [run] asks [fetch] every [intervalMs] (re-read each round, so it
 * follows the controller becoming visible or hidden) until [intervalMs] says null or the coroutine is cancelled;
 * each answer goes to [onState], each failure to [onFailure] (return false to stop). Logs `poll.start` / `poll.stop`
 * through [event] (M8: single polls are not logged). Used by `CastService` (owner Service) and the controller's
 * view model (owner Controller); [TvPollRule] decides which one runs.
 */
class TvPoller(
    private val owner: PollOwner,
    private val intervalMs: () -> Long?,
    private val fetch: suspend () -> TvStateV2,
    private val event: (String, Array<Pair<String, Any?>>) -> Unit,
) {
    suspend fun run(onState: suspend (TvStateV2) -> Boolean, onFailure: suspend (IOException) -> Boolean, first: Boolean = false) {
        var shown: Long? = null
        try {
            var now = first
            while (true) {
                val every = intervalMs() ?: return
                if (every != shown) {
                    event("poll.start", arrayOf("what" to owner.name.lowercase(), "interval" to every))
                    shown = every
                }
                if (!now) delay(every)
                now = false
                val st = try {
                    fetch()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    if (!onFailure(e)) return
                    continue
                }
                if (!onState(st)) return
            }
        } finally {
            if (shown != null) event("poll.stop", arrayOf("what" to owner.name.lowercase()))
        }
    }
}
