package app.ferry.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.ferry.AppGraph
import app.ferry.cast.CastPhase
import app.ferry.cast.CastPlan
import app.ferry.cast.CastProblem
import app.ferry.cast.CastWatch
import app.ferry.cast.IdleRule
import app.ferry.core.model.CopyInfo
import app.ferry.cast.PollOwner
import app.ferry.cast.TvPollRule
import app.ferry.cast.TvPoller
import app.ferry.cast.toCast
import app.ferry.cast.Reachability
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.CastFileServer
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CastState
import app.ferry.core.model.ControlRequest
import app.ferry.core.net.FerryException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Phone → TV casting (design §3.4, §6; plan §4.4): foreground service of type `mediaPlayback` [H14] (no daily limit,
 * unlike `dataSync` [A6]). For one session it runs the [CastFileServer] (TCP 8767, or one of the next 9 ports) over the
 * picked MediaStore files, tells the TV what to play with the phone's address as the TV sees it, then owns the one TV
 * poller (2.1 M17/M25-C9: every second while the controller is visible, else every 10 s) for the controller and the
 * notification. Started only from a visible screen or a notification action [A6]; wake/Wi-Fi locks only while a cast
 * video plays (M17). Ph18: ends by itself after 10 min with nothing playing and nothing sent (`stop` first, M25-C4).
 *
 * Ends when: idle (above); Stop (controller or notification: `stop` to the TV, server closed); the TV shows nothing any more (Back on the
 * TV); the TV has not answered for 30 s; a new cast replaces it (one session at a time).
 */
class CastService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var locks: TransferLocks
    @Volatile private var server: CastFileServer? = null
    private var job: Job? = null
    @Volatile private var sessionId = 0
    private var stopping = false
    private var lastStartId = 0
    /** `svc.stop reason=`: stopped (Stop), idle (M25-C4), tv_stopped, pc_on_tv, lost_tv, error. */
    @Volatile private var stopReason = "stopped"
    private val c get() = AppGraph.casting

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        locks = TransferLocks(this, "cast")
        AppGraph.event("svc.start", "name" to "cast")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        stopping = false
        lastStartId = startId
        AppGraph.log("cast", "service: ${intent?.action}")
        when (intent?.action) {
            ACTION_START -> {
                val id = intent.getIntExtra(EXTRA_SESSION, -1)
                val plan = c.take(id)
                if (plan == null) {
                    AppGraph.log("cast", "hand-over $id not found (process restarted?)")
                    if (!c.active) finish()
                } else {
                    start(id, plan)
                }
            }
            ACTION_CONTROL -> {
                val a = intent.getStringExtra(EXTRA_ACTION)
                val delta = intent.getLongExtra(EXTRA_DELTA_MS, 0L).takeIf { it != 0L }
                if (a != null && c.active) {
                    AppGraph.event("notif", "name" to "cast", "tapped" to 1, "action" to (a + (delta?.let { "_$it" } ?: "")))
                    c.controlAsync(ControlRequest(a, deltaMs = delta))
                } else if (!c.active) {
                    finish()
                }
            }
            ACTION_STOP -> stopCast()
            else -> if (!c.active) finish()
        }
        return START_NOT_STICKY
    }

    private fun goForeground() {
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            ServiceCompat.startForeground(this, Notifications.ID_CAST, Notifications.cast(this, c.session.value), type)
        } catch (e: Exception) { // e.g. not allowed from the background: the cast still runs while the process lives
            AppGraph.log("cast", "startForeground failed: $e")
        }
    }

    private fun start(id: Int, plan: CastPlan) {
        job?.cancel()
        closeServer()
        sessionId = id
        stopReason = "stopped"
        job = c.scope.launch {
            val home = AppGraph.homeNetworks
            val srv = CastFileServer(
                plan.files, log = { AppGraph.log("cast", it) },
                peerFilter = home::decide, onRefused = home.refusedBy("cast"), // S1, M202 (Ph21b)
            )
            home.acquire()
            val port = try {
                srv.start()
            } catch (e: IOException) {
                home.release()
                AppGraph.log("cast", "file server could not start: $e")
                end(id, CastProblem.CantServe)
                return@launch
            }
            server = srv
            val client = CastClient(AppGraph.httpClient(), plan.tv)
            try {
                val ip = client.localAddressTowardsTv()
                val all = plan.files.mapIndexed { i, f -> CastItem(srv.urlFor(i, ip), f.name, f.mime, f.source.length, f.takenMs) }
                // B7 (CO201): a TV takes 64 KB of JSON (about 340 photos): the first part goes, and the phone says so.
                val items = if (plan.kind == CastRequest.COPY) all else app.ferry.core.cast.TvOpen.window(all, 0).first
                if (items.size < all.size) c.update(id) { it.copy(count = items.size, cut = true) }
                AppGraph.log("cast", "casting ${plan.kind} ×${items.size} of ${all.size} to ${plan.tvName} at ${plan.tv}, served from $ip:$port")
                app.ferry.cast.FrontFirst.ensure(client)?.let { AppGraph.log("cast", "Ferry was not in front on the TV: front=$it") } // M201
                if (plan.kind == CopyInfo.INSTALL) {
                    // Ph32 (M2): Ferry's own APK; the TV's last copy id first, so its report of this one is recognised.
                    copyAfter = (try { client.stateV2().copy?.id } catch (e: IOException) { null }) ?: 0
                    val a = app.ferry.cast.ControlSender.send(
                        client, ControlRequest(app.ferry.core.cast.ControlV3.INSTALL, items = items, text = AppGraph.deviceName),
                    )
                    if (a != app.ferry.core.cast.CastClient.Answer.Applied) {
                        AppGraph.log("cast", "the TV did not take the Ferry update: $a")
                        end(id, if (a == app.ferry.core.cast.CastClient.Answer.OldTv) CastProblem.OldTv else CastProblem.TvRefused)
                        return@launch
                    }
                } else {
                    if (plan.kind == CastRequest.COPY) {
                        if (!hashed(id, plan, 0)) return@launch
                        copyAfter = (try { client.stateV2().copy?.id } catch (e: IOException) { null }) ?: 0
                    }
                    // 2.3 Ph50: a TV takes one file to keep at a time; the others follow when it has this one
                    client.cast(CastRequest(plan.kind, AppGraph.deviceName, plan.intervalMs, 0, if (plan.kind == CastRequest.COPY) items.take(1) else items))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FerryException.Http) {
                AppGraph.log("cast", "the TV refused the cast: $e")
                // A7 (CS8): a 2.0 TV answers 400 to a document cast (2.1 only): say the TV needs updating. Ph32: the
                // same for a copy on a TV before Ph32 (the phone checks `accepts` first; this is the fallback).
                val old = e.code == 400 && (plan.kind == CastRequest.DOCUMENT || plan.kind == CastRequest.COPY)
                val hidden = e.code == 409 && e.why == app.ferry.core.cast.ControlV3.NOT_IN_FRONT // B7 (CO213)
                end(id, if (old) CastProblem.OldTv else if (hidden) CastProblem.NotInFront else CastProblem.TvRefused)
                return@launch
            } catch (e: IOException) {
                AppGraph.log("cast", "can't reach the TV: $e")
                end(id, CastProblem.CantReachTv)
                return@launch
            }
            c.client = client
            AppGraph.prefs.rememberTv(plan.tv, plan.tvName, plan.tvId) // for next time [A24]
            c.update(id) { it.copy(phase = CastPhase.Playing) }
            refreshNotification()
            if (plan.kind == CastRequest.COPY) copyRest(id, plan, client, srv)
            else if (plan.kind == CopyInfo.INSTALL) followCopy(id, client, copyAfter) else follow(id, client)
        }
    }

    /** The checksum of file [n]: a TV keeps a copy only with it. false = it can't be read any more, the session has ended. */
    private suspend fun hashed(id: Int, plan: CastPlan, n: Int): Boolean {
        if (plan.files[n].checked != null) return true
        end(id, CastProblem.CantServe, "copy_failed")
        return false
    }

    /** 2.3 Ph50: follows the first copy, then sends and follows the others, one by one. The first that fails ends it. */
    private suspend fun copyRest(id: Int, plan: CastPlan, client: CastClient, srv: CastFileServer) {
        for (n in plan.files.indices) {
            val last = n == plan.files.lastIndex
            if (!followCopy(id, client, copyAfter, last) || last) return
            c.update(id) { it.copy(copied = n + 1) }
            copyAfter = c.session.value?.copy?.id ?: copyAfter
            if (!hashed(id, plan, n + 1)) return
            val f = plan.files[n + 1]
            try {
                client.cast(CastRequest(plan.kind, AppGraph.deviceName, plan.intervalMs, 0, listOf(CastItem(srv.urlFor(n + 1, client.localAddressTowardsTv()), f.name, f.mime, f.source.length, f.takenMs))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) { // it was there a second ago: refused, or gone
                AppGraph.log("cast", "copy ${n + 2} of ${plan.files.size} not taken: $e")
                end(id, if (e is FerryException.Http) CastProblem.TvRefused else CastProblem.LostTv, "copy_lost")
                return
            }
        }
    }

    /** Ph32 (M2): the TV's copy id before this session's copy / update was sent (its report has a higher id). */
    @Volatile private var copyAfter = 0

    /**
     * Ph32 (M2): a copy / Ferry update runs until the TV reports it done (state `copy`, every second); the file server
     * and the Wi-Fi lock stay meanwhile. A TV silent for 30 s → lost; no report of it within 20 s → refused.
     * true = kept; the session ends with the [last] one.
     */
    private suspend fun followCopy(id: Int, client: CastClient, after: Int, last: Boolean = true): Boolean {
        val t0 = SystemClock.elapsedRealtime()
        val reach = Reachability(t0, LOST_TV_MS)
        locks.acquire(c.scope)
        var shown: String? = null
        while (true) {
            delay(1_000)
            val now = SystemClock.elapsedRealtime()
            val v2 = try {
                client.stateV2()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (reach.failed(now)) {
                    AppGraph.log("cast", "the TV has not answered for ${LOST_TV_MS / 1000} s during a copy: $e")
                    end(id, CastProblem.LostTv, "lost_tv")
                    return false
                }
                continue
            }
            reach.ok(now)
            val cp = v2.copy?.takeIf { it.id > after }
            if (cp == null) {
                if (now - t0 > COPY_REPORT_MS) {
                    AppGraph.log("cast", "the TV never reported the copy")
                    end(id, CastProblem.TvRefused, "copy_lost")
                    return false
                }
                continue
            }
            c.update(id) { it.copy(copy = cp, tvV2 = v2) }
            if (cp.state != shown) {
                shown = cp.state
                refreshNotification()
            }
            if (cp.done) {
                AppGraph.event("copy", "kind" to cp.kind, "result" to cp.state, "size" to cp.size, "to" to "tv")
                // M242: the TV's installer waits for the remote's OK (the phone says so).
                if (cp.state == CopyInfo.INSTALLER) AppGraph.event("remote_needed", "reason" to "installer")
                val ok = cp.state == CopyInfo.OK || cp.state == CopyInfo.INSTALLER
                if (!ok || last) {
                    if (ok) c.update(id) { it.copy(copied = it.count) }
                    end(id, if (ok) null else CastProblem.CopyFailed, if (ok) "copied" else "copy_failed")
                }
                return ok
            }
        }
    }

    /**
     * The session's poller (M17, M25-C9: this service owns the polling while a phone cast runs; 1 s while the
     * controller is visible, else 10 s): feeds the session, the notification, the wake/Wi-Fi locks (only while a
     * cast video plays) and the idle rule (not playing and no command for 10 min → `stop` first, then the end, M25-C4).
     */
    private suspend fun follow(id: Int, client: CastClient) {
        val watch = CastWatch()
        val reach = Reachability(SystemClock.elapsedRealtime(), LOST_TV_MS)
        val idle = IdleRule(SystemClock.elapsedRealtime(), AppGraph.debugCastIdleMs.takeIf { it > 0 } ?: IdleRule.LIMIT_MS)
        var shown: Any? = null
        val poller = TvPoller(
            PollOwner.Service,
            { TvPollRule.intervalMs(castRunning = true, controllerVisible = c.remoteVisible.get() > 0) },
            { client.stateV2() },
        ) { name, kv -> AppGraph.detailed(name, *kv) }
        poller.run(onState = { v2 ->
            val now = SystemClock.elapsedRealtime()
            reach.ok(now)
            AppGraph.lastTvCaps = v2.caps // U7 on the phone (preview warning, Play anyway)
            val st = v2.toCast()
            if (st.kind != CastState.IDLE) c.update(id) { it.copy(tvState = st, tvV2 = v2) } // the controller keeps the last item shown
            if (watch.replacedByPc(v2.source)) {
                AppGraph.log("cast", "the TV shows a file from the PC now: session over")
                end(id, CastProblem.Replaced, "pc_on_tv")
                return@run false
            }
            if (watch.onState(st)) {
                AppGraph.log("cast", "the TV shows nothing any more: session over")
                end(id, CastProblem.StoppedOnTv, "tv_stopped")
                return@run false
            }
            if (IdleRule.wantLocks(st.kind, st.playing)) locks.acquire(c.scope) else locks.release()
            idle.onState(st.playing, now)
            if (c.lastCommandAt > 0) idle.onCommand(c.lastCommandAt)
            if (idle.idle(now)) {
                AppGraph.log("cast", "nothing played and nothing was sent for ${idle.limitMs / 1000} s: stop")
                withTimeoutOrNull(3_000) { c.control(ControlRequest(ControlRequest.STOP)) } // the TV goes back home first
                end(id, null, "idle")
                return@run false
            }
            val now2 = Triple(st.title, st.playing, st.index)
            if (now2 != shown) {
                shown = now2
                refreshNotification()
            }
            true
        }, onFailure = { e ->
            if (reach.failed(SystemClock.elapsedRealtime())) {
                AppGraph.log("cast", "the TV has not answered for ${LOST_TV_MS / 1000} s: $e")
                end(id, CastProblem.LostTv, "lost_tv")
                false
            } else {
                true
            }
        })
    }

    /** Stop on the controller or the notification: `stop` to the TV (at most 3 s), then the session ends. */
    private fun stopCast() {
        val id = sessionId
        if (!c.active) {
            finish()
            return
        }
        job?.cancel()
        c.scope.launch {
            withTimeoutOrNull(3_000) { c.control(ControlRequest(ControlRequest.STOP)) }
            end(id, null, "stopped")
        }
    }

    /** Session [id] is over: published, then the service stops (unless a newer session took over). */
    private fun end(id: Int, problem: CastProblem?, reason: String = "error") {
        stopReason = reason
        c.update(id) { it.copy(phase = CastPhase.Ended, problem = problem) }
        main.post { if (sessionId == id) finish() }
    }

    /** Main thread. Stops unless a newer start arrived meanwhile (then that one carries on) [PB10]. */
    private fun finish() {
        if (stopping) return
        if (!stopSelfResult(lastStartId)) return
        stopping = true
        job?.cancel()
        closeServer()
        c.client = null
        locks.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        AppGraph.log("cast", "service stopped")
        AppGraph.event("svc.stop", "name" to "cast", "reason" to stopReason)
    }

    private fun refreshNotification() {
        main.post { if (!stopping) Notifications.notifyCast(this, Notifications.cast(this, c.session.value)) }
    }

    private fun closeServer() {
        server?.let {
            it.close()
            AppGraph.homeNetworks.release()
        }
        server = null
    }

    override fun onDestroy() {
        job?.cancel()
        closeServer()
        c.client = null
        locks.release()
        if (c.active) {
            AppGraph.event("svc.stop", "name" to "cast", "reason" to "destroyed_busy")
            c.update(sessionId) { it.copy(phase = CastPhase.Ended) } // stopped by the system
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "app.ferry.action.CAST_START"
        const val ACTION_CONTROL = "app.ferry.action.CAST_CONTROL"
        const val ACTION_STOP = "app.ferry.action.CAST_STOP"
        const val EXTRA_SESSION = "app.ferry.extra.CAST_SESSION"
        const val EXTRA_ACTION = "app.ferry.extra.CAST_ACTION"
        const val EXTRA_DELTA_MS = "app.ferry.extra.CAST_DELTA_MS"
        private const val LOST_TV_MS = 30_000L
        private const val COPY_REPORT_MS = 20_000L

        /** From a visible screen (Remote's Stop) [A6]. */
        fun stop(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, CastService::class.java).setAction(ACTION_STOP))
        }

        fun start(ctx: Context, sessionId: Int) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, CastService::class.java).setAction(ACTION_START).putExtra(EXTRA_SESSION, sessionId))
        }
    }
}
