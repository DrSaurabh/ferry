package app.ferry.cast

import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.CastFile
import app.ferry.core.model.CastState
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class CastPhase { Starting, Playing, Ended }

/** Why a cast ended other than by the phone's Stop (shown on the Remote). */
enum class CastProblem { CantServe, CantReachTv, TvRefused, StoppedOnTv, LostTv, OldTv, CopyFailed, NotInFront, Replaced }

/** One Play on TV session (design §6), as the Remote and the notification show it. */
data class CastSession(
    val id: Int,
    val tv: HostPort,
    val tvName: String,
    val kind: String,
    val count: Int,
    val phase: CastPhase,
    /** The TV's last `GET /api/v1/state` answer (2.0 fields; [tvV2] the whole v2 answer). */
    val tvState: CastState? = null,
    val tvV2: TvStateV2? = null,
    /** Set when the session ended by itself (null = still going, or stopped with Stop). */
    val problem: CastProblem? = null,
    /** Ph32 (M2): a copy / Ferry update ([kind] `copy` | `install`): the TV's report of it (state `copy`). */
    val copy: app.ferry.core.model.CopyInfo? = null,
    /** B7 (CO201): more was picked than the TV takes in one go; it has the first part ([count] = what it has). */
    val cut: Boolean = false,
    /** 2.3 Ph50: of several files to copy, this many are on the TV; [count] = all of them. */
    val copied: Int = 0,
)

/** What the picker hands to CastService (in-process, like the send hand-over [CP8]). */
class CastPlan(val tv: HostPort, val tvName: String, val kind: String, val files: List<CastFile>, val intervalMs: Long,
    /** 2.3: the TV's id, if it has told one (remembered with its name and address). */
    val tvId: String? = null)

/**
 * The process-wide cast state (`AppGraph.cast` of the plan, `AppGraph.casting` here): the current [session] for the
 * Remote, Home and the notification, the hand-over of a [CastPlan] to `CastService`, and [control] for the Remote's
 * buttons (the service registers its [client]).
 */
class Casting(private val log: (String) -> Unit) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _session = MutableStateFlow<CastSession?>(null)
    val session: StateFlow<CastSession?> = _session
    private val ids = AtomicInteger()
    private val plans = ConcurrentHashMap<Int, CastPlan>()

    /** The TV of the running session (set by CastService once the cast was accepted). */
    @Volatile var client: CastClient? = null

    /** Controller screens on display: the service then asks the TV for its state every second (else every 10 s, M17). */
    val remoteVisible = AtomicInteger()

    /** `SystemClock.elapsedRealtime()` of the last command the phone sent to a TV (idle rule, M25-C4); 0 = none. */
    @Volatile var lastCommandAt = 0L

    /** A cast is starting or running (update banner "busy" rule [B21], Home's card). */
    val active: Boolean get() = _session.value?.phase.let { it == CastPhase.Starting || it == CastPhase.Playing }

    /** Registers [plan] as the new session (Starting) and returns the id the service takes it with. */
    fun handOver(plan: CastPlan): Int {
        val id = ids.incrementAndGet()
        plans[id] = plan
        _session.value = CastSession(id, plan.tv, plan.tvName, plan.kind, plan.files.size, CastPhase.Starting)
        return id
    }

    fun take(id: Int): CastPlan? = plans.remove(id)

    /** Screenshot tour only (Ph10): shows [s] on the Remote / Home without a running cast (null clears it). */
    @androidx.annotation.VisibleForTesting
    fun showForTest(s: CastSession?) {
        _session.value = s
    }

    /** Changes session [id] (ignored once a newer session replaced it). */
    fun update(id: Int, f: (CastSession) -> CastSession) {
        synchronized(this) {
            val s = _session.value
            if (s != null && s.id == id) _session.value = f(s)
        }
    }

    /** One control to the TV (controller, notification actions); false if there is no cast or the TV didn't take it. */
    suspend fun control(c: ControlRequest): Boolean {
        val cl = client ?: return false
        return try {
            ControlSender.send(cl, c) is CastClient.Answer.Applied
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            log("control ${c.action} failed: $e")
            false
        }
    }

    fun controlAsync(c: ControlRequest) {
        scope.launch { control(c) }
    }
}

/** A v2 state answer as the 2.0 subset the notification and [CastWatch] read. */
fun TvStateV2.toCast(): CastState =
    CastState(kind, index, count, title, playing, positionMs, durationMs, intervalMs)

/**
 * Every control the phone sends to a TV (plan §2.4): an `id` (the phone's log `seq` of the `ctl.tx` line, CP127),
 * `ctl.tx id= action=` before and `ctl.ack id= ms= result=` after (`applied`, `ignored:<why>`, `old_tv`, `failed`),
 * and the idle rule's command clock ([Casting.lastCommandAt]).
 */
object ControlSender {
    private val last = java.util.concurrent.atomic.AtomicLong()

    suspend fun send(client: CastClient, c: ControlRequest): CastClient.Answer {
        val id = synchronized(this) {
            val n = maxOf(last.get() + 1, app.ferry.AppGraph.events.lastSeq + 1)
            last.set(n)
            app.ferry.AppGraph.event("ctl.tx", "id" to n, "action" to c.action)
            n
        }
        app.ferry.AppGraph.casting.lastCommandAt = android.os.SystemClock.elapsedRealtime()
        val t0 = android.os.SystemClock.elapsedRealtime()
        fun ms() = android.os.SystemClock.elapsedRealtime() - t0
        val a = try {
            client.controlV2(c.copy(id = id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            app.ferry.AppGraph.event("ctl.ack", "id" to id, "ms" to ms(), "result" to "failed")
            throw e
        }
        app.ferry.AppGraph.event("ctl.ack", "id" to id, "ms" to ms(), "result" to resultText(a))
        return a
    }

    fun resultText(a: CastClient.Answer): String = when (a) {
        CastClient.Answer.Applied -> "applied"
        is CastClient.Answer.Ignored -> "ignored:${a.why}"
        CastClient.Answer.OldTv -> "old_tv"
    }
}
