package app.ferry.ui.phone.controller

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.ferry.AppGraph
import app.ferry.cast.ControlSender
import app.ferry.cast.PollOwner
import app.ferry.cast.TvPollRule
import app.ferry.cast.TvPoller
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.ControlV3
import app.ferry.core.cast.FrontMessages
import app.ferry.core.cast.FrontNote
import app.ferry.core.cast.FrontRules
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * The controller's connection (design §2, M17, M25-C9, R10): one [CastClient] to the chosen TV. While the controller
 * is visible and no phone cast runs it owns the TV poller (1 s); while a phone cast runs, `CastService` polls and the
 * screen reads the session's state instead (no second poller). [reconnect] (entry, `ON_RESUME`, Try again) asks the
 * TV at once. 2.2 (B19, design §6.3): only when every poll of the last 10 s failed → [lost] ("TV not found — is Ferry
 * open on the TV?") and one `not_found kind=tv name=<the TV tried>` line; polling goes on, so
 * the TV is found again by itself. Commands go through [CommandChannel] (CS12) and [ControlSender] (`ctl.tx`/`ctl.ack`); the answer's note
 * (`not_foreground`, old TV) is shown under the status line.
 */
class ControllerViewModel : ViewModel() {
    val state = MutableStateFlow<TvStateV2?>(null)
    val lost = MutableStateFlow(false)
    val note = MutableStateFlow(AckNote.None)
    @Volatile var tv: HostPort? = null
        private set
    private var client: CastClient? = null
    private var poll: Job? = null
    @Volatile private var visible = false

    /** Browse already opened by itself on this visit of the controller (M21: once per visit). */
    var browseAutoShown = false

    /** The time the last successful state answer arrived (tests: reconnect time). */
    @Volatile var lastOkAt = 0L
        private set

    /** B19: the 10-s rule (debug `UNREACHABLE_S`); one per controller, reset when another TV is chosen. */
    private val unreachable = app.ferry.core.net.UnreachableTimer(
        { SystemClock.elapsedRealtime() },
        AppGraph.debugUnreachableMs.takeIf { it > 0 } ?: app.ferry.core.net.UnreachableTimer.LIMIT_MS,
    )

    fun use(hp: HostPort) {
        if (hp == tv && client != null) return
        tv = hp
        unreachable.reset()
        client = CastClient(AppGraph.httpClient(), hp)
        state.value = null
        lost.value = false
        reconnect()
    }

    fun setVisible(v: Boolean) {
        visible = v
        if (!v) openNote.value = OpenNote.None
        if (v) reconnect() else poll?.cancel()
    }

    /** Asks the TV now and keeps polling while this controller owns the poller. */
    fun reconnect() {
        val c = client ?: return
        poll?.cancel()
        if (!visible) return
        poll = viewModelScope.launch {
            TvPoller(
                PollOwner.Controller,
                { if (AppGraph.casting.active) null else TvPollRule.intervalMs(castRunning = false, controllerVisible = visible) },
                { c.stateV2() },
            ) { name, kv -> AppGraph.detailed(name, *kv) }.run(onState = { st ->
                unreachable.probe(true)
                lastOkAt = SystemClock.elapsedRealtime()
                if (lost.value) {
                    AppGraph.log("cast", "controller: TV answers again")
                    AppGraph.event("conn", "peer" to "tv", "result" to "found") // A7 (CO22, R10)
                }
                lost.value = false
                state.value = st
                if (st.foreground != false && frontNote.value == FrontNote.BlockedBanner) frontNote.value = FrontNote.None
                maybeAutoFront(st)
                AppGraph.lastTvCaps = st.caps
                true
            }, onFailure = { e ->
                if (unreachable.probe(false) == app.ferry.core.net.Reach.NotFound && !lost.value) {
                    AppGraph.log("cast", "controller: TV not answering: $e")
                    AppGraph.event("conn", "peer" to "tv", "result" to "lost") // A7 (CO22, R10)
                    // B20: the device actually tried (the TV's name, else its address), never the PC's.
                    val name = AppGraph.prefs.lastTvName?.takeIf { AppGraph.prefs.lastTv == tv } ?: tv?.host ?: "unknown"
                    AppGraph.event("not_found", "kind" to "tv", "name" to name, "unreachable_s" to unreachable.unreachableS())
                    lost.value = true
                }
                true
            }, first = true)
        }
    }

    /**
     * CS12 (design §5.2.3): every command goes through one serial channel (one in flight, in order); continuous
     * values (absolute zoom/volume, scrub moves) through its latest slot ([sendLatest]).
     */
    private val channel = CommandChannel(viewModelScope, { SystemClock.elapsedRealtime() }) { deliver(it) }

    /** One command to the TV (the screen's buttons and pad), in order after the ones before it. */
    fun send(c: ControlRequest) = channel.send(c)

    /** Ph35 (X2): what came of an `open` from the PC tab, when it needs words. */
    enum class OpenNote { None, Cut, OldTv, Failed }

    val openNote = MutableStateFlow(OpenNote.None)
    @Volatile private var openPlan: app.ferry.core.cast.TvOpen.Plan? = null

    /** Ph35: the PC tab's `open`; [st] = the TV's state now (a TV without the book reader is not asked). */
    fun open(p: app.ferry.core.cast.TvOpen.Plan, st: TvStateV2?) {
        openNote.value = OpenNote.None
        if (app.ferry.core.cast.TvOpen.tvTooOld(p, st)) return opened(p, "old_tv")
        openPlan = p
        send(p.request)
    }

    private fun opened(p: app.ferry.core.cast.TvOpen.Plan, result: String) {
        AppGraph.event("tv.open", "from" to "pc", "kind" to p.request.kind, "items" to p.request.items?.size, "cut" to if (p.cut) "yes" else "no",
            "result" to result)
        openNote.value = when {
            result == "applied" -> if (p.cut) OpenNote.Cut else OpenNote.None
            result == "old_tv" -> OpenNote.OldTv
            else -> OpenNote.Failed
        }
    }

    /** A continuous value (slider drag, pinch, scrub move): only the newest is sent, ≤ 10/s (scrub ≤ 5/s). */
    fun sendLatest(c: ControlRequest) = channel.sendLatest(c)

    /**
     * Ph29c (R25, design §5.4): what the phone shows about bringing Ferry to the front; [frontBusy] while a `front` is
     * on its way. `blocked` is remembered per TV ([blockedBefore]); its long message is shown once ([FrontNote.BlockedOnce]).
     */
    val frontNote = MutableStateFlow(FrontNote.None)
    val frontBusy = MutableStateFlow(false)

    fun blockedBefore(): Boolean = tv?.host?.let { it in AppGraph.prefs.frontBlockedTvs } == true

    /** The banner's button (and the once-per-app-start try for a TV that blocked before): `front` in order. */
    fun openOnTv() {
        frontBusy.value = true
        send(ControlRequest(ControlV3.FRONT))
    }

    /** Design §5.4: a TV that blocked before gets one automatic `front` per app start, in case a TV update changed things. */
    private fun maybeAutoFront(st: TvStateV2) {
        if (st.foreground != false || !FrontMessages.autoTry(blockedBefore(), frontTriedThisStart)) return
        frontTriedThisStart = true
        openOnTv()
    }

    private fun frontDone(result: String, t0: Long, logged: Boolean = false) {
        val before = blockedBefore()
        if (!logged) AppGraph.event("front", "result" to result, "ms" to SystemClock.elapsedRealtime() - t0)
        if (result == FrontRules.BLOCKED) tv?.host?.let { AppGraph.prefs.frontBlockedTvs = AppGraph.prefs.frontBlockedTvs + it }
        if ((result == FrontRules.OK || result == FrontRules.SLOW) && before) // R208: slow = it does not block
             tv?.host?.let { AppGraph.prefs.frontBlockedTvs = AppGraph.prefs.frontBlockedTvs - it }
        frontNote.value = FrontMessages.after(result, before)
        frontBusy.value = false
    }

    private suspend fun deliver(c: ControlRequest) {
        val cl = client ?: return
        val t0 = SystemClock.elapsedRealtime()
        try {
            // M201: an `open` (Browse) to a TV whose Ferry is not in front: `front` first, the open after it came up.
            if (c.action == ControlRequest.OPEN && state.value?.foreground == false) {
                app.ferry.cast.FrontFirst.ensure(cl)?.let { frontDone(it, t0, logged = true) }
            }
            val a = ControlSender.send(cl, c)
            openPlan?.takeIf { it.request === c }?.let { openPlan = null; opened(it, ControlSender.resultText(a)) }
            if (c.action == ControlV3.FRONT) {
                frontDone(
                    when (a) {
                        CastClient.Answer.Applied -> FrontRules.OK
                        CastClient.Answer.Ignored(FrontRules.BLOCKED) -> FrontRules.BLOCKED
                        CastClient.Answer.Ignored(FrontRules.SLOW) -> FrontRules.SLOW
                        else -> FrontRules.NO_ANSWER
                    },
                    t0,
                )
                reconnect()
                return
            }
            note.value = ControllerStateMap.note(a)
            // The screen follows at once after a discrete command (not after every slider value: no poll storm).
            if (a == CastClient.Answer.Applied && !AppGraph.casting.active && !ControllerStateMap.continuous(c)) reconnect()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            AppGraph.log("cast", "controller: ${c.action} not sent: $e")
            openPlan?.takeIf { it.request === c }?.let { openPlan = null; opened(it, "failed") }
            if (c.action == ControlV3.FRONT) frontDone(FrontRules.NO_ANSWER, t0)
        }
    }

    /** Zoom | Volume choice per TV screen kind (design §5.2.2: video → Fire TV volume, photo/PDF → Zoom; M230). */
    val sliderModes = MutableStateFlow<Map<CardKind, SliderMode>>(emptyMap())

    fun setSliderMode(kind: CardKind, m: SliderMode) {
        sliderModes.value = sliderModes.value + (kind to m)
    }

    /** M230: "More controls" open or closed, remembered (prefs). */
    val moreOpen = MutableStateFlow(AppGraph.prefs.ctlMoreOpen)

    fun setMoreOpen(open: Boolean) {
        moreOpen.value = open
        AppGraph.prefs.ctlMoreOpen = open
    }

    /** B20: one `slider` line per gesture (start and end value, not every step; requirements §7). */
    fun sliderEvent(mode: SliderMode, start: String, end: String) {
        AppGraph.event("slider", "mode" to mode.name.lowercase(), "start" to start, "end" to end)
    }

    override fun onCleared() {
        poll?.cancel()
    }


    companion object {
        /** Design §5.4: the automatic `front` to a TV that blocked before is tried once per app start (process). */
        @Volatile private var frontTriedThisStart = false
    }
}
