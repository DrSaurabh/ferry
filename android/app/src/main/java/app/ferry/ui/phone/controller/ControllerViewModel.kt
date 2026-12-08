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
 * the TV is found again by itself. Commands go through [ControlSender] (`ctl.tx`/`ctl.ack`); the answer's note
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

    /** One command to the TV (the screen's buttons and pad). */
    fun send(c: ControlRequest) {
        val cl = client ?: return
        viewModelScope.launch {
            try {
                val a = ControlSender.send(cl, c)
                note.value = ControllerStateMap.note(a)
                if (a == CastClient.Answer.Applied && !AppGraph.casting.active) reconnect() // the screen follows at once
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                AppGraph.log("cast", "controller: ${c.action} not sent: $e")
            }
        }
    }

    override fun onCleared() {
        poll?.cancel()
    }

}
