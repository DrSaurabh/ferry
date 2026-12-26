package app.ferry.ui.tv

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.cast.CastStateMapper
import app.ferry.core.cast.CastSink
import app.ferry.core.cast.ControlV3
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CastState
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ControlResult
import app.ferry.core.model.TvStateV2
import app.ferry.core.model.ZoomInfo
import kotlinx.coroutines.flow.MutableStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * The TV's side of casting (design §5.5, plan §4.10): `CastReceiverServer` calls it on server threads; it hands the
 * cast to the UI through [show] (the TV shows it **on top of whatever is showing**, see `TvRoot`) and the phone's
 * controls through [ControlBus] (2.1, CP118; v2 actions through [TvRemoteBridge], [TvVolume], [TvTextTargets]);
 * [state] answers from @Volatile snapshots ([snapshot] for a cast, refreshed every 500 ms by the cast screen, else
 * [TvStates.hub]; plan §3.3: never blocks on the main thread). Every control is logged `ctl.rx id= action= result=`.
 *
 * B78: the cast is a slot of its own ([show]) rather than a screen pushed on the back stack: Back on the TV, a stop
 * from the phone or a lost phone simply empty it, and in the debug loopback (phone mode, `CAST_RECEIVER`) the phone's
 * own screens stay on the back stack while the "TV" picture is drawn in a corner.
 */
object CastSinkImpl : CastSink {
    /** One cast on screen; [id] changes with every new cast (a new cast replaces the one showing). */
    data class Show(val id: Int, val req: CastRequest, val fromIp: String)

    private val main = Handler(Looper.getMainLooper())
    private val ids = AtomicInteger()

    val show = MutableStateFlow<Show?>(null)

    /** The cast's state (2.0 fields; idle = no cast). `GET /api/v1/state` answers it while a cast is on screen. */
    @Volatile var snapshot: CastState = CastStateMapper.IDLE

    /** The activity (keep-screen-on on a cast [A10]); set by [CastReceiverHost]. */
    @Volatile internal var activity: WeakReference<Activity>? = null

    /** Tests and the log: what arrived ("cast video ×1", "control pause", …); the last [MAX_RECEIVED] only (O11). */
    val received = CopyOnWriteArrayList<String>()
    private const val MAX_RECEIVED = 200

    private fun note(what: String) {
        received += what
        while (received.size > MAX_RECEIVED) received.removeAt(0)
    }

    override fun onCast(req: CastRequest, fromIp: String): Boolean {
        if (req.kind == CastRequest.COPY) { // Ph32 (M2): kept in files/received/, nothing is shown over the screen
            note("copy ${req.items.firstOrNull()?.name}")
            return TvCopy.copy(req, fromIp)
        }
        val s = Show(ids.incrementAndGet(), req, fromIp)
        snapshot = CastStateMapper.starting(req)
        note("cast ${req.kind} ×${req.items.size}")
        main.post {
            if (AppGraph.isTv) app.ferry.ui.overlay.OverlayHost.closeAll("cast") // B13: the cast replaces what was on show
            show.value = s
            AppGraph.log("cast", "showing ${req.kind} ×${req.items.size} from '${req.from}' ($fromIp)")
            val from = req.from.ifBlank { fromIp }
            Toast.makeText(AppGraph.app, AppGraph.app.getString(R.string.playing_from, from), Toast.LENGTH_LONG).show()
            activity?.get()?.let { KeepScreenOn.poke(it) } // the screen stays on (the player / viewer also pin it)
        }
        return true
    }

    override fun onControl(c: ControlRequest): ControlResult {
        note(describe(c))
        val r = route(c)
        AppGraph.event("ctl.rx", "id" to c.id, "action" to c.action, "result" to r.logText)
        return r
    }

    /** "control pause"; v2 actions with their value ("control key up", "control open photos ×1 start=0", …). */
    private fun describe(c: ControlRequest): String = "control ${c.action}" + when (c.action) {
        ControlRequest.KEY -> " ${c.key}"
        ControlRequest.SEEK_TO -> " ${c.positionMs}"
        ControlRequest.ZOOM -> " " + (c.zoom ?: c.level?.let { "level $it" } ?: "pan")
        ControlRequest.VOLUME -> " " + (c.volume ?: "level ${c.level?.toInt()}")
        ControlRequest.TEXT -> " ${c.text}" + if (c.submit == true) " submit" else ""
        ControlRequest.OPEN -> " ${c.kind} ×${c.items?.size ?: 0} start=${c.start ?: 0}"
        else -> ""
    }

    private fun route(c: ControlRequest): ControlResult {
        // Ph29a (design §5.3): scrub / frame / speed / loop go to the video player on show (main thread, answered
        // with its reason, B355). Ph29c (§5.4, M201): `front` brings Ferry to the front (also while not on screen).
        if (c.action in PLAYER_V3) return playerV3(c)
        if (c.action == ControlV3.FRONT) return TvFront.front()
        if (c.action == ControlV3.INSTALL) return TvCopy.install(c) // Ph32 (M2): Ferry's own update from the phone
        val casting = snapshot.kind != CastState.IDLE
        return when (c.action) {
            ControlRequest.STOP -> when {
                casting -> {
                    main.post { stop("stopped from the phone") }
                    ControlResult.APPLIED
                }
                // an outbox player / viewer, or (A7, CS5) an outbox document
                ControlBus.accepts(ControlRequest.TOGGLE) || app.ferry.ui.reader.tv.TvDocState.isOpen || app.ferry.ui.reader.tv.TvBookState.isOpen -> TvRemoteBridge.stopScreen()
                else -> ControlResult.APPLIED // nothing showing: as 2.0 (200)
            }
            ControlRequest.KEY -> TvRemoteBridge.key(c.key!!)
            ControlRequest.VOLUME -> c.level?.let { TvVolume.set(it.toInt()) } ?: TvVolume.adjust(c.volume!!)
            ControlRequest.TEXT -> TvTextTargets.apply(c.text!!, c.submit == true)
            ControlRequest.OPEN -> TvRemoteBridge.open(c)
            else -> when {
                // 2.0 behaviour kept for a cast: every 2.0 action is taken while one is on screen.
                ControlBus.accepts(c.action) || (casting && c.action in ControlRequest.ACTIONS) ->
                    if (ControlBus.offer(c)) ControlResult.APPLIED else ControlResult.ignored(ControlResult.NO_PLAYER)
                c.action == ControlRequest.ZOOM -> ControlResult.ignored(ControlResult.NOT_ZOOMABLE)
                else -> ControlResult.ignored(ControlResult.NO_PLAYER)
            }
        }
    }

    private val PLAYER_V3 = setOf(ControlV3.SCRUB, ControlV3.FRAME, ControlV3.SPEED, ControlV3.LOOP)

    /**
     * B355: the v3 player actions run on the main thread and the server thread waits for the answer (≤ 2 s), so the
     * phone gets `ignored:loop_too_short` / `passthrough` as designed. No video player on show → `no_player`.
     */
    private fun playerV3(c: ControlRequest): ControlResult {
        if (TvPlayerState.host == null) return ControlResult.ignored(ControlResult.NO_PLAYER)
        val answer = java.util.concurrent.atomic.AtomicReference<String?>(ControlResult.NO_PLAYER)
        val done = java.util.concurrent.CountDownLatch(1)
        main.post {
            try {
                val h = TvPlayerState.host
                answer.set(if (h == null) ControlResult.NO_PLAYER else h.v3(c)) // null = applied
                if (h != null && c.action != ControlV3.FRAME) h.view?.showController()
            } finally {
                done.countDown()
            }
        }
        if (!done.await(2, java.util.concurrent.TimeUnit.SECONDS)) return ControlResult.ignored(ControlResult.NO_PLAYER)
        return answer.get()?.let { ControlResult.ignored(it) } ?: ControlResult.APPLIED
    }

    /** Ph32 (B388): every answer says what else this TV takes and how the last copy from a phone went. */
    override fun state(): TvStateV2 = baseState().copy(accepts = TvCopy.accepts, copy = TvCopy.info.value)

    private fun baseState(): TvStateV2 {
        // M201: Ferry is not in front (the standby listener answers): `foreground:false` and nothing else.
        if (!CastReceiverHost.inFront) return TvStateV2(
            api = ControlV3.API, app = app.ferry.BuildConfig.VERSION_NAME, device = AppGraph.deviceName,
            foreground = false, timeMs = System.currentTimeMillis(),
        )
        val s = snapshot
        if (s.kind == CastState.IDLE) return TvStates.hub.snapshot()
        if (s.kind == CastRequest.DOCUMENT) return TvStates.hub.snapshot() // the document screen publishes `cast_doc` (Ph17b)
        val screen = if (s.kind == CastRequest.VIDEO) TvStateV2.SCREEN_CAST_VIDEO else TvStateV2.SCREEN_CAST_PHOTOS
        // Ph17a: the zoom of the cast's player / viewer (the phone zooms whatever is shown, R8).
        val base = TvStateV2.fromCast(s, screen).copy(zoom = TvZoom.currentInfo ?: ZoomInfo())
        // CO10 (Ph28b): a photo cast reports its shuffle / date line and whether any photo has a date.
        val st = if (s.kind == CastRequest.PHOTOS && TvViewerState.open) {
            base.copy(shuffle = TvViewerState.shuffle, dateLine = TvViewerState.dateLine, dateAvailable = TvViewerState.dateAvailable)
        } else base
        return TvStates.hub.snapshot(st)
    }

    /** Main thread: ends the cast on screen (Back on the TV, stop from the phone, phone lost, Ferry left the screen). */
    fun stop(why: String) {
        if (show.value != null) AppGraph.log("cast", "cast ended: $why")
        show.value = null
        snapshot = CastStateMapper.IDLE
    }

    /** The screen showing cast [id] reports its state (ignored once that cast has ended or been replaced). */
    fun report(id: Int, s: CastState) {
        if (show.value?.id == id) snapshot = s
    }
}
