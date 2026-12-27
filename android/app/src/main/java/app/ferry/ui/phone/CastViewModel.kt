package app.ferry.ui.phone

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceId
import app.ferry.media.Prepared
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.cast.CastPhase
import app.ferry.cast.CastPlan
import app.ferry.cast.CastProblem
import app.ferry.cast.TvAddress
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.media.CastFiles
import app.ferry.media.VideoProbe
import app.ferry.cast.CapsVerdict
import app.ferry.core.cast.CastFile
import app.ferry.media.MediaPick
import app.ferry.media.PickerMode
import app.ferry.net.BroadcastAddress
import app.ferry.service.CastService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Ph35 (X2, B262): something chosen in the PC or Send tab for the TV. The TV tab takes it as soon as its TV answers
 * (its finding, chooser, typed address and `front` are the TV tab's own); leaving that tab or Cancel drops it.
 */
sealed class TvPending {
    abstract val name: String
    val at: Long = android.os.SystemClock.elapsedRealtime()

    /** Files on the PC: the TV opens them itself (`open`). */
    class Open(val plan: app.ferry.core.cast.TvOpen.Plan) : TvPending() {
        override val name get() = plan.name
    }

    /** Photos / videos of this phone: a cast, as from the TV tab's pickers. */
    class Cast(override val name: String, val mode: PickerMode, val picks: List<MediaPick>) : TvPending()
}

/** A TV to cast to: its receiver's address and name; 2.3: its id, if it has told one. */
data class TvChoice(val hp: HostPort, val name: String, val id: String? = null)

/**
 * Play on TV and the Remote (plan §4.3, design §4.1.5, §6): finds the TV (the **remembered last TV first**, used at
 * once if it answers [A24]; otherwise a broadcast for `device_type "tv"`, one TV → chosen, several → the user picks),
 * or, when no TV answers the broadcast, the address typed from the TV's home screen [tryAddress] (audit O2),
 * hands the picked items to `CastService`, and sends the Remote's controls. Activity-scoped (shared by both screens).
 */
class CastViewModel : ViewModel() {
    val finding = MutableStateFlow(false)
    val found = MutableStateFlow<List<TvChoice>>(emptyList())
    val chosen = MutableStateFlow<TvChoice?>(null)
    val preparing = MutableStateFlow(false)
    val session = AppGraph.casting.session
    private var findJob: Job? = null

    /** Ph35: waiting for the TV ([TvPending]); null = nothing. */
    val pending = MutableStateFlow<TvPending?>(null)

    /** B7 (CO213): what waited for the TV in vain for 2 min (its name); shown until something else is chosen. */
    val waitedOut = MutableStateFlow<String?>(null)

    fun dropPending(why: String) {
        val p = pending.value ?: return
        if (why == "timeout") waitedOut.value = p.name
        pending.value = null
        AppGraph.event("tv.open", "from" to if (p is TvPending.Open) "pc" else "send", "result" to why)
    }

    /** Finds completed so far (tests wait for the one their screen started). */
    @Volatile var findsDone = 0
        private set

    /**
     * B405: a look replaced by a newer one (entering the TV tab starts two) must not end the newer one's "Looking…":
     * the screen said "TV not found" while it was still looking.
     */
    private var findNo = 0

    private fun findEnded(n: Int) {
        if (n != findNo) return
        finding.value = false
        findsDone++
    }

    fun find() {
        findJob?.cancel()
        chosen.value = null
        found.value = emptyList()
        finding.value = true
        val n = ++findNo
        findJob = viewModelScope.launch {
            try {
                // B19 (design §6.3): "TV not found" only when the remembered TV and the broadcast failed for 10 s in
                // a row; until then the screen keeps "Connecting to the TV…" (finding) and asks again every second.
                val unreachable = app.ferry.core.net.UnreachableTimer(
                    { android.os.SystemClock.elapsedRealtime() },
                    AppGraph.debugUnreachableMs.takeIf { it > 0 } ?: app.ferry.core.net.UnreachableTimer.LIMIT_MS,
                )
                while (true) {
                    val last = AppGraph.prefs.lastTv
                    val id = AppGraph.prefs.lastTvId
                    // 2.3 (design §1.4): by its id, if it is known; another TV may have the address by now
                    if (last != null && (if (id == null) answers(last) else AppGraph.devices.bind(DeviceKey(id, ""), last) != null)) {
                        chosen.value = TvChoice(last, AppGraph.prefs.lastTvName ?: last.host, id)
                        AppGraph.log("cast", "remembered TV $last answers")
                        scanOthers() // M3: are there more TVs? (the TV chip offers the chooser then)
                        return@launch
                    }
                    if (last != null) AppGraph.log("cast", "remembered TV $last does not answer: broadcast")
                    val tvs = AppGraph.connection.discoverTvs().map { TvChoice(HostPort(it.host, it.port), it.name, it.id?.takeIf(DeviceId::ok)) }.distinctBy { it.hp }
                    AppGraph.log("cast", "TVs found: ${tvs.map { "${it.name} at ${it.hp}" }}")
                    if (tvs.isNotEmpty() || unreachable.probe(false) == app.ferry.core.net.Reach.NotFound) {
                        if (tvs.isEmpty()) {
                            // B20: the TV actually tried (the remembered one), or "any" when only the broadcast was tried.
                            val name = if (last != null) AppGraph.prefs.lastTvName ?: last.host else "any"
                            AppGraph.event("not_found", "kind" to "tv", "name" to name, "unreachable_s" to unreachable.unreachableS())
                        }
                        found.value = tvs
                        others.value = tvs
                        // M3 (Ph32): one TV → it; several → the remembered default if it is among them, else the
                        // person picks (NoTvCard's list).
                        (tvs.singleOrNull() ?: tvs.filter { if (id != null) it.id == id else it.name == AppGraph.prefs.lastTvName }.singleOrNull())
                            ?.let { chosen.value = it }
                        return@launch
                    }
                    delay(1_000)
                }
            } finally {
                findEnded(n)
            }
        }
    }

    /**
     * M19: while Play on TV is visible and no TV was found, a quiet broadcast on the [app.ferry.net.RetrySchedule]
     * (10 s for a minute, then 60 s). Nothing on screen changes unless a TV answers; never while the user types an
     * address or a find/choice is in progress.
     */
    fun retryQuietly(retry: Int) {
        if (finding.value || chosen.value != null || found.value.isNotEmpty() || addressEditing) return
        if (findJob?.isActive == true) return
        findJob = viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            val tvs = AppGraph.connection.discoverTvs().map { TvChoice(HostPort(it.host, it.port), it.name, it.id?.takeIf(DeviceId::ok)) }.distinctBy { it.hp }
            if (retry <= 1 || tvs.isNotEmpty()) {
                AppGraph.detailed("disc", "target" to "tv", "result" to if (tvs.isEmpty()) "not_found" else "found",
                    "ms" to System.currentTimeMillis() - t0, "retry" to retry)
            }
            if (tvs.isEmpty() || finding.value || chosen.value != null || addressEditing) return@launch
            AppGraph.log("cast", "TVs found on retry $retry: ${tvs.map { "${it.name} at ${it.hp}" }}")
            found.value = tvs
            if (tvs.size == 1) chosen.value = tvs[0]
        }
    }

    // ---- "Enter the TV's address" (audit O2): the way in when the broadcast finds no TV.
    var addressEditing by mutableStateOf(false)
    var address by mutableStateOf(TextFieldValue(""))
    /** A string resource to show under the field (bad address / no answer), or null. */
    var addressProblem by mutableStateOf<Int?>(null)

    fun beginAddress() {
        val prefill = BroadcastAddress.firstThreeOctets(AppGraph.network.ownIpv4)
        address = TextFieldValue(prefill, TextRange(prefill.length))
        addressProblem = null
        addressEditing = true
    }

    /**
     * Uses the typed TV if its receiver answers; it is remembered at once as the last TV [A24], so the next
     * Play on TV finds it without a broadcast.
     */
    fun tryAddress(text: String = address.text) {
        val hp = TvAddress.parse(text)
        if (hp == null) {
            addressProblem = R.string.cast_address_bad
            return
        }
        findJob?.cancel()
        addressProblem = null
        chosen.value = null
        found.value = emptyList()
        finding.value = true
        val n = ++findNo
        findJob = viewModelScope.launch {
            try {
                if (answers(hp)) {
                    AppGraph.prefs.rememberTv(hp, hp.host, null)
                    chosen.value = TvChoice(hp, hp.host)
                    addressEditing = false
                    AppGraph.log("cast", "typed TV address $hp answers: remembered")
                } else {
                    addressProblem = R.string.cast_address_no_answer
                    AppGraph.log("cast", "typed TV address $hp does not answer")
                }
            } finally {
                findEnded(n)
            }
        }
    }

    /** The TV's receiver answers `GET /api/v1/state` within 2.5 s. */
    private suspend fun answers(hp: HostPort): Boolean = try {
        withTimeoutOrNull(2_500) { CastClient(AppGraph.httpClient(), hp).state() } != null
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        false
    }

    /** M3 (Ph32): the chosen TV is the default from now on (global, by id, name and address; rule 12). */
    fun choose(t: TvChoice) {
        chosen.value = t
        AppGraph.prefs.rememberTv(t.hp, t.name, t.id)
    }

    /** M3 (Ph32): every TV that answered the last broadcast (the TV chip opens the chooser when more than one). */
    val others = MutableStateFlow<List<TvChoice>>(emptyList())
    private var othersAt = 0L

    /** A quiet broadcast for other TVs, at most once a minute. */
    fun scanOthers() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (othersAt != 0L && now - othersAt < 60_000) return
        othersAt = now
        viewModelScope.launch {
            others.value = AppGraph.connection.discoverTvs().map { TvChoice(HostPort(it.host, it.port), it.name, it.id?.takeIf(DeviceId::ok)) }.distinctBy { it.hp }
            // the TV remembered by name and address tells its id here (design §1.4)
            val told = others.value.firstOrNull { it.hp == AppGraph.prefs.lastTv && it.id != null }
            if (told != null && AppGraph.prefs.lastTvId == null) AppGraph.prefs.rememberTv(told.hp, told.name, told.id)
        }
    }

    /** U7 (Ph18): the picked videos the last TV can't decode; the screen asks "Play anyway" before the cast. */
    val tooLarge = MutableStateFlow<List<String>>(emptyList())
    private var pendingAnyway: (() -> Unit)? = null

    fun playAnyway() {
        tooLarge.value = emptyList()
        pendingAnyway?.invoke()
        pendingAnyway = null
    }

    fun cancelTooLarge() {
        tooLarge.value = emptyList()
        pendingAnyway = null
    }

    /**
     * The picker's "Play on TV" (from the visible screen [A6]): MediaStore names/types/sizes off the main thread, then
     * `CastService`; [onStarted] opens the controller. Videos the last TV can't decode (its `caps`, U7) first show
     * "4K — too large for this TV" with Play anyway ([tooLarge]).
     */
    fun start(ctx: Context, mode: PickerMode, picks: List<MediaPick>, anyway: Boolean = false, onStarted: () -> Unit) {
        val tv = chosen.value ?: return
        if (preparing.value || picks.isEmpty()) return
        val app = ctx.applicationContext
        viewModelScope.launch {
            preparing.value = true
            val files = try {
                withContext(Dispatchers.IO) {
                    if (!anyway && mode == PickerMode.CastVideo) {
                        val big = picks.filter { p ->
                            val uri = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, p.id)
                            val v = VideoProbe.read(app, uri)
                            v != null && CapsVerdict.tooLarge(v.width, v.height, v.rotation, v.mime, AppGraph.lastTvCaps)
                        }
                        if (big.isNotEmpty()) {
                            AppGraph.log("cast", "${big.size} video(s) too large for ${tv.name}: asking")
                            pendingAnyway = { start(ctx, mode, picks, anyway = true, onStarted = onStarted) }
                            tooLarge.value = big.map { it.id.toString() }
                            return@withContext emptyList<CastFile>()
                        }
                    }
                    CastFiles.build(app.contentResolver, picks)
                }
            } finally {
                preparing.value = false
            }
            if (tooLarge.value.isNotEmpty()) return@launch
            if (files.isEmpty()) {
                Toast.makeText(app, R.string.cast_nothing, Toast.LENGTH_LONG).show()
                return@launch
            }
            val kind = if (mode == PickerMode.CastVideo) CastRequest.VIDEO else CastRequest.PHOTOS
            val interval = AppGraph.prefs.slideshowSeconds.coerceIn(1, 60) * 1000L
            begin(ctx, CastPlan(tv.hp, tv.name, kind, files, interval, tv.id), onStarted)
        }
    }

    /** Browse "A document (PDF or text)" (CP140, PO7, E7): one `ACTION_OPEN_DOCUMENT` result cast as `kind:document`. */
    fun startDocument(ctx: Context, uri: android.net.Uri, onStarted: () -> Unit) {
        val tv = chosen.value ?: return
        if (preparing.value) return
        val app = ctx.applicationContext
        viewModelScope.launch {
            preparing.value = true
            val f = try {
                withContext(Dispatchers.IO) { CastFiles.document(app.contentResolver, uri) }
            } finally {
                preparing.value = false
            }
            if (f == null) {
                Toast.makeText(app, R.string.cast_nothing, Toast.LENGTH_LONG).show()
                return@launch
            }
            begin(ctx, CastPlan(tv.hp, tv.name, CastRequest.DOCUMENT, listOf(f), 5_000, tv.id) /* the TV wants interval_ms > 0 on every cast */, onStarted)
        }
    }

    /**
     * Ph32 (M2): Browse › "A file for the TV" — one file from the system chooser (any type ≤ 2 GB), always hashed
     * (`X-Ferry-Sha256`, B386), sent as `kind:"copy"`; the TV keeps it in From phones. The controller stays.
     */
    fun startCopy(ctx: Context, uri: android.net.Uri) {
        val tv = chosen.value ?: return
        if (preparing.value) return
        val app = ctx.applicationContext
        viewModelScope.launch {
            preparing.value = true
            val f = try {
                withContext(Dispatchers.IO) { CastFiles.copy(app.contentResolver, uri) }
            } finally {
                preparing.value = false
            }
            if (f == null) {
                Toast.makeText(app, R.string.copy_too_big, Toast.LENGTH_LONG).show()
                return@launch
            }
            begin(ctx, CastPlan(tv.hp, tv.name, CastRequest.COPY, listOf(f), 5_000, tv.id)) { }
        }
    }

    /**
     * 2.3 Ph50 (design §2.4): Send to a TV that still has 2.2: today's copy for each file, one after the other (it takes no
     * more at once), each with its checksum. [onStarted] is not called when a running copy goes on instead.
     */
    fun startCopies(ctx: Context, tv: Device, p: Prepared, onStarted: () -> Unit) {
        val app = ctx.applicationContext
        viewModelScope.launch {
            val files = withContext(Dispatchers.IO) { p.items.mapNotNull { CastFiles.copy(app.contentResolver, it) } }
            if (files.size < p.items.size) Toast.makeText(app, app.resources.getQuantityString(R.plurals.copy_left_out, p.items.size - files.size, p.items.size - files.size), Toast.LENGTH_LONG).show()
            if (files.isEmpty()) return@launch
            val at = TvChoice(tv.address, tv.key.name.ifBlank { tv.host }, tv.key.id)
            begin(ctx, CastPlan(at.hp, at.name, CastRequest.COPY, files, 5_000, at.id)) {
                chosen.value = at // the controller is this TV's
                onStarted()
            }
        }
    }

    /**
     * Ph32 (M2, design §6.6): "Update Ferry on the TV" — this phone's own APK (hashed), sent with `{"action":"install"}`;
     * the TV checks it is Ferry's and opens its installer (the remote confirms, M242). false = this phone's Ferry is a
     * split install and can't be shared (M225).
     */
    fun startInstall(ctx: Context): Boolean {
        val tv = chosen.value ?: return true
        if (preparing.value) return true
        val appCtx = ctx.applicationContext
        val apk = app.ferry.setup.SetupHost.ownApk(appCtx) ?: return false
        viewModelScope.launch {
            preparing.value = true
            val f = try {
                withContext(Dispatchers.IO) {
                    val src = app.ferry.core.setup.FileRangeSource(apk)
                    app.ferry.core.cast.CastFile("Ferry.apk", "application/vnd.android.package-archive", src, sha256 = sha256(apk))
                }
            } catch (e: java.io.IOException) {
                AppGraph.log("cast", "own APK not readable: $e")
                null
            } finally {
                preparing.value = false
            }
            if (f != null) begin(ctx, CastPlan(tv.hp, tv.name, app.ferry.core.model.CopyInfo.INSTALL, listOf(f), 5_000, tv.id)) { }
        }
        return true
    }

    private fun sha256(f: java.io.File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val b = ByteArray(64 * 1024)
            while (true) {
                val n = i.read(b)
                if (n < 0) break
                md.update(b, 0, n)
            }
        }
        return app.ferry.core.util.Hex.encode(md.digest())
    }

    /** B7 (CS209, CO204): something running on the TV that [go] would end; `ReplaceDialog` asks first. */
    class Replace(val copyRuns: Boolean, val go: () -> Unit)

    val replace = MutableStateFlow<Replace?>(null)

    fun answerReplace(yes: Boolean) {
        val r = replace.value ?: return
        replace.value = null
        if (yes) r.go()
    }

    private fun begin(ctx: Context, plan: CastPlan, onStarted: () -> Unit) {
        val running = session.value?.takeIf { AppGraph.casting.active }?.kind
        if (app.ferry.cast.ReplaceRule.ask(running, plan.kind)) {
            val copyRuns = running == CastRequest.COPY || running == app.ferry.core.model.CopyInfo.INSTALL
            replace.value = Replace(copyRuns) { launchCast(ctx, plan, onStarted) }
        } else {
            launchCast(ctx, plan, onStarted)
        }
    }

    private fun launchCast(ctx: Context, plan: CastPlan, onStarted: () -> Unit) {
        val id = AppGraph.casting.handOver(plan)
        AppGraph.log("cast", "play ${plan.files.size} item(s) on ${plan.tvName} (${plan.kind})")
        try {
            CastService.start(ctx, id)
        } catch (e: Exception) { // e.g. Ferry left the screen while preparing (no service start from the background)
            AppGraph.log("cast", "cast service not started: $e")
            AppGraph.casting.update(id) { it.copy(phase = CastPhase.Ended, problem = CastProblem.CantServe) }
            return
        }
        onStarted()
    }

    fun control(action: String, deltaMs: Long? = null, intervalMs: Long? = null) =
        AppGraph.casting.controlAsync(ControlRequest(action, deltaMs, intervalMs))

    fun stop(ctx: Context) = CastService.stop(ctx)
}
