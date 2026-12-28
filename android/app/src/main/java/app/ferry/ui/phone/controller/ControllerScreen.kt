package app.ferry.ui.phone.controller

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.cast.CastPhase
import app.ferry.cast.CastStateMapper
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import app.ferry.net.RetrySchedule
import app.ferry.player.ResumeRule
import app.ferry.ui.common.LogError
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.phone.CastViewModel
import app.ferry.ui.phone.TvAddressEntry
import app.ferry.ui.phone.TvChoice
import app.ferry.ui.phone.TvPending
import kotlinx.coroutines.delay
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.FerryChip

/**
 * The phone controller (design §2; M20, M21, M24, M25-C3/C5/C10; R1–R11): status line, touch pad, TV Back /
 * Ferry home / TV Menu, a context card for what the TV shows (video, slideshow, document; zoom; the TV's text field),
 * volume, Browse. The TV comes from [CastViewModel] (remembered TV first, broadcast, typed address); while a phone
 * cast runs, the TV is that cast's and its state comes from `CastService`'s poller (one poller, M25-C9). The phone's
 * Back leaves this screen and is never sent to the TV. The screen never scrolls (M20); the pad takes what is left.
 */
@Composable
fun ControllerScreen(nav: Navigator, castVm: CastViewModel, vm: ControllerViewModel = viewModel()) {
    val ctx = LocalContext.current
    val session by castVm.session.collectAsState()
    val chosen by castVm.chosen.collectAsState()
    val finding by castVm.finding.collectAsState()
    val found by castVm.found.collectAsState()
    val own by vm.state.collectAsState()
    val lost by vm.lost.collectAsState()
    val note by vm.note.collectAsState()
    val casting = session?.phase.let { it == CastPhase.Starting || it == CastPhase.Playing }
    val tv: TvChoice? = session?.takeIf { casting }?.let { TvChoice(it.tv, it.tvName) } ?: chosen
    val st: TvStateV2? = if (casting) session?.tvV2 ?: own else own

    BackHandler(enabled = nav.stack.size > 1) { nav.pop() } // 2.2: at the TV tab's root Back goes to Send (PhoneRoot)
    // The cast service polls every second while this shows. A7 (CO20, M17): "shows" = the activity is started, not
    // only composed, so a phone locked on the controller falls back to the 10 s poll.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        var shown = false
        fun show(v: Boolean) {
            if (v == shown) return
            shown = v
            if (v) AppGraph.casting.remoteVisible.incrementAndGet() else AppGraph.casting.remoteVisible.decrementAndGet()
            vm.setVisible(v)
        }
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) show(true) else if (e == Lifecycle.Event.ON_STOP) show(false)
        }
        owner.lifecycle.addObserver(obs) // replays ON_START when already started
        onDispose {
            owner.lifecycle.removeObserver(obs)
            show(false)
            // Browse opens by itself once per visit: the picker opened from Browse comes back to the same visit.
            if (nav.current !is app.ferry.ui.nav.Screen.Picker) vm.browseAutoShown = false
            // Ph35: left before the TV answered → it must not start by itself later (a rotation keeps it).
            if ((ctx as? android.app.Activity)?.isChangingConfigurations != true) {
                castVm.dropPending("cancelled")
                castVm.waitedOut.value = null
            }
        }
    }
    LaunchedEffect(Unit) { if (castVm.chosen.value == null && !casting) castVm.find() }
    LaunchedEffect(tv?.hp) { tv?.let { vm.use(it.hp) } }
    LaunchedEffect(casting) { if (!casting) vm.reconnect() } // the cast ended: this screen polls again
    // R10: back on screen → ask the TV at once (the remembered one; a broadcast when there is none).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (tv != null) vm.reconnect() else if (!castVm.finding.value) castVm.find()
    }
    // M19: no TV found → look again quietly (10 s for a minute, then 60 s).
    val retry = remember { RetrySchedule(SystemClock.elapsedRealtime()) }
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { // A7 (CO20): no quiet search while Ferry is not on screen
          while (true) {
            delay(1_000)
            val now = SystemClock.elapsedRealtime()
            if (castVm.finding.value || castVm.chosen.value != null || castVm.found.value.isNotEmpty()) retry.reset(now)
            else if (retry.due(now)) castVm.retryQuietly(retry.fired(now))
          }
        }
    }

    val view = ControllerStateMap.map(st, lost = lost && !casting)
    var browse by rememberSaveable { mutableStateOf(false) }
    var browseByItself by rememberSaveable { mutableStateOf(false) }
    // M21: the TV is idle on its home screen → Browse opens at once (once per visit).
    // Only on a fresh answer of this visit (a remembered idle state from before a cast must not open it) and never
    // while a phone cast starts or runs (back from the picker).
    val enteredAt = remember { SystemClock.elapsedRealtime() }
    val fresh = own != null && vm.lastOkAt >= enteredAt
    // Ph35 (X2, B262): what the PC or Send tab chose for the TV, as soon as this TV answers (at most 2 min later).
    val pending by castVm.pending.collectAsState()
    LaunchedEffect(pending, tv?.hp, casting) {
        val p = pending ?: return@LaunchedEffect
        castVm.waitedOut.value = null
        vm.browseAutoShown = true // Browse must not cover it
        while (true) {
            if (SystemClock.elapsedRealtime() - p.at > PENDING_MS) return@LaunchedEffect castVm.dropPending("timeout")
            if (tv != null) {
                if (p is TvPending.Cast) break
                val answered = if (casting) castVm.session.value?.phase == CastPhase.Playing
                    else vm.state.value != null && vm.lastOkAt >= enteredAt && !vm.lost.value
                if (vm.tv == tv.hp && answered) break
            }
            delay(100)
        }
        castVm.pending.value = null
        when (p) {
            is TvPending.Open -> vm.open(p.plan, if (casting) castVm.session.value?.tvV2 else vm.state.value)
            is TvPending.Cast -> {
                castVm.choose(tv!!)
                castVm.start(ctx, p.mode, p.picks) { }
            }
        }
    }
    val openNote by vm.openNote.collectAsState()
    LaunchedEffect(view.idle, fresh, casting) {
        // 2.3 Ph50: Send to a TV that still has 2.2 ends here; Browse must not cover the line that says how it went
        if (casting && session?.kind.let { it == app.ferry.core.model.CastRequest.COPY || it == app.ferry.core.model.CopyInfo.INSTALL }) vm.browseAutoShown = true
        // 2.3 Ph61 (B688): Browse opened by itself for an idle TV and then something started: it must not lie over it.
        // One the user opened stays.
        if (casting && browseByItself) {
            browse = false
            browseByItself = false
        }
        if (view.idle && fresh && !casting && !vm.browseAutoShown) {
            vm.browseAutoShown = true
            browse = true
            browseByItself = true
        }
    }
    val send: (ControlRequest) -> Unit = { vm.send(it) }
    val sendLatest: (ControlRequest) -> Unit = { vm.sendLatest(it) }
    // 2.2 (Ph29b): a v3 TV gets the one Zoom | Volume control, More controls, scrub and continuous pinch.
    val v3 = ControllerStateMap.v3(st)
    val modes by vm.sliderModes.collectAsState()
    val moreOpen by vm.moreOpen.collectAsState()
    val sliderMode = st?.takeIf { v3 }?.let { ControllerStateMap.sliderMode(it, view.card, modes[view.card]) }
    var pinch by remember { mutableStateOf<Double?>(null) }
    var pinchFrom by remember { mutableStateOf(1.0) }
    val more = MoreArgs(v3, moreOpen, { vm.setMoreOpen(it) }, sendLatest)

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("controller"),
        // B365: a v3 TV's video controller uses 6 dp gaps (no scrolling at 360×800 with More controls open).
        verticalArrangement = Arrangement.spacedBy(if (v3 && view.card == CardKind.Video) 6.dp else 8.dp),
    ) {
        // B364: with a v3 TV's video card the tab-root title and the "Playing …" line are left out (mockup
        // `phone-tv-more`: the card names the video; no scrolling at 360×800); a pushed controller keeps its Back.
        val compactTop = v3 && view.card == CardKind.Video
        if (!compactTop || nav.stack.size > 1) PhoneTopBar(stringResource(R.string.controller_title), showBack = nav.stack.size > 1)
        StatusLine(tv?.name, view, st, finding && tv == null, nameOnly = compactTop)
        if (!casting) TvChooserChip(castVm, tv) // M3 (Ph32): more than one TV → "TV: <name> ▾"
        pending?.let { p ->
            Row(Modifier.fillMaxWidth().testTag("ctl-pending"), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.tv_open_waiting, p.name), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                FerryTonalButton(onClick = onClickLogged("controller.pending_cancel") { castVm.dropPending("cancelled") }) { Text(stringResource(R.string.cancel)) }
            }
        }
        val openText = when (openNote) {
            ControllerViewModel.OpenNote.None -> null
            ControllerViewModel.OpenNote.Cut -> R.string.tv_open_cut
            ControllerViewModel.OpenNote.OldTv -> R.string.tv_open_old_tv
            ControllerViewModel.OpenNote.Failed -> R.string.tv_open_failed
        }?.let { stringResource(it) }
        if (openText != null) {
            if (openNote != ControllerViewModel.OpenNote.Cut) LogError(openText)
            Text(openText, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("ctl-open-note"),
                color = if (openNote == ControllerViewModel.OpenNote.Cut) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        }
        if (casting && session?.cut == true) Text(stringResource(R.string.tv_open_cut), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("ctl-cast-cut")) // B7 (CO201)
        val waitedOut by castVm.waitedOut.collectAsState()
        waitedOut?.let {
            val text = stringResource(R.string.tv_open_waited_out, it) // B7 (CO213)
            LogError(text)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ctl-waited-out"))
        }
        // How the phone's cast seen on this screen ended (2.0 Remote's line): "Stopped on the TV.", "Lost connection…".
        var seenCast by remember { mutableStateOf<Int?>(null) }
        if (casting) seenCast = session?.id
        val copyKinds = setOf(app.ferry.core.model.CastRequest.COPY, app.ferry.core.model.CopyInfo.INSTALL)
        session?.takeIf { it.id == seenCast && it.kind in copyKinds }?.let { CopyLine(it) } // Ph32 (M2)
        session?.takeIf { it.id == seenCast && it.phase == CastPhase.Ended && it.kind !in copyKinds && it.problem != app.ferry.cast.CastProblem.Replaced }?.let { ended ->
            val why = when (ended.problem) {
                null -> R.string.cast_ended
                app.ferry.cast.CastProblem.CantServe -> R.string.cast_cant_serve
                app.ferry.cast.CastProblem.CantReachTv -> R.string.cast_cant_reach_tv
                app.ferry.cast.CastProblem.TvRefused -> R.string.cast_tv_refused
                app.ferry.cast.CastProblem.StoppedOnTv -> R.string.cast_stopped_on_tv
                app.ferry.cast.CastProblem.LostTv -> R.string.cast_lost_tv
                app.ferry.cast.CastProblem.OldTv -> R.string.ctl_old_tv // A7 (CS8)
                app.ferry.cast.CastProblem.NotInFront -> R.string.ctl_not_foreground
                app.ferry.cast.CastProblem.Replaced -> R.string.cast_ended // not shown: the TV plays a PC file, its card says so
                app.ferry.cast.CastProblem.CopyFailed -> R.string.cast_ended // copies have their own line (CopyLine)
            }
            Text(stringResource(why), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("remote-ended"))
        }
        if (session?.phase == CastPhase.Starting) Text(stringResource(R.string.cast_starting, session?.tvName ?: ""), modifier = Modifier.testTag("ctl-starting"))
        when (note) {
            AckNote.NotForeground -> Text(stringResource(R.string.ctl_not_foreground), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ctl-note"))
            AckNote.OldTv -> Text(stringResource(R.string.ctl_old_tv), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ctl-note"))
            AckNote.Passthrough -> Text(stringResource(R.string.ctl_passthrough), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ctl-note"))
            AckNote.LoopTooShort -> Text(stringResource(R.string.ctl_loop_too_short), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ctl-note"))
            AckNote.None -> {}
        }
        if (tv == null && !finding && castVm.findsDone > 0) { // not before the first look (no false "not found")
            NoTvCard(castVm, found)
        } else if (view.status == StatusKind.NotFound) {
            val msg = stringResource(R.string.ctl_not_found)
            LogError(msg)
            Card(Modifier.fillMaxWidth().testTag("ctl-not-found")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(msg, style = MaterialTheme.typography.bodyLarge)
                    FerryTonalButton(onClick = onClickLogged("controller.try_again") { castVm.find(); vm.reconnect() }) { Text(stringResource(R.string.try_again)) }
                }
            }
        } else if (view.status == StatusKind.OldTv) {
            val msg = stringResource(R.string.ctl_old_tv)
            LogError(msg)
            Text(msg, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("ctl-old-tv"))
        }
        FrontBanner(vm, view.notInFront)
        // Ph32 (M2, design §6.6): the TV's Ferry is older than the phone's → "Update Ferry on the TV".
        if (!casting && app.ferry.core.cast.TvFeatures.offerUpdate(st, app.ferry.BuildConfig.VERSION_NAME)) UpdateTvRow(castVm, tv, st!!)
        if (view.cardOnTop && st != null) ContextCard(view, st, casting, send, more) { castVm.stop(ctx) }
        if (v3 && st != null && sliderMode != null && view.pad) {
            ZoomVolumeControl(
                st = st,
                mode = if (pinch != null) SliderMode.Zoom else sliderMode,
                onMode = { vm.setSliderMode(view.card, it) },
                send = send,
                sendLatest = sendLatest,
                onSlider = { m, a, b -> vm.sliderEvent(m, a, b) },
                pinchLevel = pinch,
            )
        }
        if (view.pad) {
            TouchPad(
                zoomLevel = st?.zoom?.level ?: 1.0,
                description = stringResource(R.string.ctl_pad),
                modifier = Modifier.fillMaxWidth().weight(1f).heightIn(min = 96.dp),
                onKey = { send(ControlRequest(ControlRequest.KEY, key = it)) },
                onPan = { dx, dy -> send(ControlRequest(ControlRequest.ZOOM, panDx = dx, panDy = dy)) },
                onZoom = { send(ControlRequest(ControlRequest.ZOOM, zoom = it)) },
                // R21 [PS220a]: a v3 TV zooms continuously with the pinch (absolute levels, conflated); the control
                // shows Zoom while pinching.
                onPinch = st?.takeIf { v3 && it.zoom.zoomable }?.let { s0 -> { ratio: Float? ->
                    if (ratio == null) {
                        pinch?.let { vm.sliderEvent(SliderMode.Zoom, SliderMath.zoomText(pinchFrom), SliderMath.zoomText(it)) }
                        pinch = null
                    } else {
                        if (pinch == null) pinchFrom = s0.zoom.level
                        val lv = SliderMath.pinchLevel(pinchFrom, ratio, SliderMath.zoomRange(s0.zoom.min, s0.zoom.max, s0.zoom.kind))
                        pinch = lv
                        sendLatest(ControlRequest(ControlRequest.ZOOM, level = lv))
                    }
                } },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvKeyButton("controller.tv_back", R.string.ctl_tv_back, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.KEY, key = "back")) }
                TvKeyButton("controller.ferry_home", R.string.ctl_ferry_home, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.KEY, key = "home")) }
                TvKeyButton("controller.tv_menu", R.string.ctl_tv_menu, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.KEY, key = "menu")) }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (!view.cardOnTop && st != null && view.card != CardKind.None) ContextCard(view, st, casting, send, more) { castVm.stop(ctx) }
        if (!v3 && view.zoomRow && view.card != CardKind.Doc) ZoomRow(send)
        view.textField?.let { TextFieldRow(it, send) }
        if (!v3 && !view.cardOnTop && view.volume && st?.volume != null) VolumeRow(st, send)
        FerryButton(
            onClick = onClickLogged("controller.browse") { browse = true; browseByItself = false },
            enabled = tv != null,
            modifier = Modifier.fillMaxWidth().heightIn(min = if (v3 && view.card == CardKind.Video) 48.dp else 52.dp).testTag("ctl-browse"), // B365
        ) { Text(stringResource(R.string.ctl_browse), style = MaterialTheme.typography.titleMedium) }
    }
    if (browse && tv != null) {
        BrowseSheet(nav, castVm, tv, onOpen = { vm.open(it, st) }, onDismiss = { browse = false; browseByItself = false }, st = st)
    }
}

/** Ph35: how long something chosen in another tab waits for the TV (later it would start as a surprise). */
private const val PENDING_MS = 120_000L

/** "Living room TV · Playing video.mp4", "Slideshow 3/41", "Ferry home". */
@Composable
private fun StatusLine(tvName: String?, view: ControllerView, st: TvStateV2?, finding: Boolean, nameOnly: Boolean = false) {
    val text = when {
        finding -> stringResource(R.string.cast_finding)
        view.status == StatusKind.Connecting -> stringResource(R.string.ctl_connecting)
        view.status == StatusKind.Home -> stringResource(R.string.ctl_status_home)
        view.status == StatusKind.Video && st != null ->
            stringResource(if (st.playing) R.string.ctl_status_playing else R.string.ctl_status_paused, st.title ?: "")
        view.status == StatusKind.Photos && st != null ->
            stringResource(if (st.playing) R.string.ctl_status_slideshow else R.string.ctl_status_photo, st.index + 1, st.count)
        view.status == StatusKind.Doc && st != null -> st.page?.let { stringResource(R.string.ctl_status_doc, st.title ?: "", it.n, it.of) }
            ?: stringResource(R.string.ctl_status_doc_plain, st.title ?: "")
        view.status == StatusKind.Other -> stringResource(R.string.ctl_status_other)
        else -> ""
    }
    Column {
        if (tvName != null) Text(tvName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("ctl-tv"))
        if (text.isNotEmpty() && !nameOnly) Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("ctl-status"))
    }
}

/** No TV yet: "TV not found — is Ferry open on the TV?", Try again, several TVs to choose from, or a typed address. */
@Composable
private fun NoTvCard(castVm: CastViewModel, found: List<TvChoice>) {
    Card(Modifier.fillMaxWidth().testTag("ctl-no-tv")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (found.size > 1) {
                Text(stringResource(R.string.cast_choose_tv), style = MaterialTheme.typography.titleMedium)
                for (t in found) {
                    FerryTonalButton(onClick = onClickLogged("controller.choose_tv") { castVm.choose(t) }, Modifier.fillMaxWidth()) { Text("${t.name} (${t.hp.host})") }
                }
            } else {
                val msg = stringResource(R.string.ctl_not_found)
                LogError(msg)
                Text(msg, style = MaterialTheme.typography.bodyLarge)
                FerryTonalButton(onClick = onClickLogged("controller.find_again") { castVm.find() }) { Text(stringResource(R.string.try_again)) }
                TvAddressEntry(castVm)
            }
        }
    }
}

/** "TV Back", "Ferry home", "TV Menu": TV-side keys carry a small TV icon (M20). */
@Composable
private fun TvKeyButton(id: String, label: Int, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClickLogged(id, onClick), modifier = modifier.heightIn(min = 48.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 6.dp)) {
        Icon(painterResource(R.drawable.ic_stat_cast), contentDescription = null, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(3.dp))
        // B398: two lines with big text on a small phone ("Ferry home" was cut to "Ferry"); one line normally.
        Text(stringResource(label), maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.labelMedium)
    }
}

/** What the TV shows (design §2 context card): video, slideshow or document; volume in its header (M20). */
@Composable
private fun ContextCard(view: ControllerView, st: TvStateV2, casting: Boolean, send: (ControlRequest) -> Unit, more: MoreArgs, stopCast: () -> Unit) {
    Card(Modifier.fillMaxWidth().testTag("ctl-card")) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!more.v3 && view.volume && st.volume != null) VolumeRow(st, send)
            when (view.card) {
                CardKind.Video -> VideoCard(st, send, more) { StopButton(casting, send, stopCast, compact = true) }
                CardKind.Photos -> PhotosCard(st, send)
                CardKind.Doc -> DocCard(st, send, more.v3)
                CardKind.None -> {}
            }
            // v3 video: Stop sits at the end of the "More controls" line (no scrolling at 360×800, B363).
            if ((view.card == CardKind.Video && !more.v3) || view.card == CardKind.Photos) StopButton(casting, send, stopCast, compact = false)
        }
    }
}

/** Stop (red): the full-width button, or compact at the end of the v3 video card's "More controls" line. */
@Composable
private fun StopButton(casting: Boolean, send: (ControlRequest) -> Unit, stopCast: () -> Unit, compact: Boolean) {
    val ctx = LocalContext.current
    Button(
        onClick = onClickLogged("controller.stop") { if (casting) stopCast() else send(ControlRequest(ControlRequest.STOP)) },
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        modifier = (if (compact) Modifier else Modifier.fillMaxWidth()).heightIn(min = 40.dp).semantics { contentDescription = ctx.getString(R.string.remote_stop) },
        contentPadding = if (compact) ButtonDefaults.TextButtonContentPadding else ButtonDefaults.ContentPadding,
    ) {
        Icon(painterResource(R.drawable.ic_stop), contentDescription = null)
        Spacer(Modifier.width(if (compact) 4.dp else 8.dp))
        Text(stringResource(R.string.remote_stop))
    }
}

/** The v3 parts of the context card (M230 More controls, B16 scrub, the latest slot). */
class MoreArgs(val v3: Boolean, val open: Boolean, val onOpen: (Boolean) -> Unit, val sendLatest: (ControlRequest) -> Unit)

@Composable
private fun VideoCard(st: TvStateV2, send: (ControlRequest) -> Unit, more: MoreArgs, stop: @Composable () -> Unit) {
    // v3: the times sit on the title line (no scrolling at 360×800, B363); 2.1 TV: under the seek bar as before.
    val titleRow = @Composable { times: String? ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(st.title ?: "", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("remote-item"))
            if (times != null) Text(times, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.padding(start = 8.dp).testTag("remote-progress"))
        }
    }
    // The slider follows the TV; while the finger is on it only the local thumb moves. A v3 TV gets `scrub`
    // start/move/end (moves conflated ≤ 5/s, B16); an older TV `seek_to` on release. After release the chosen
    // position stays until the TV is within ±1.5 s of it or 4 s pass (pending seek, B16).
    var dragging by remember { mutableStateOf<Float?>(null) }
    val pending = remember { PendingSeek { SystemClock.elapsedRealtime() } }
    val dur = st.durationMs.coerceAtLeast(1)
    val tvPos = pending.shown(st.positionMs)
    val pos = dragging ?: (tvPos.toFloat() / dur).coerceIn(0f, 1f)
    val seekDesc = stringResource(R.string.ctl_seek)
    val shownPos = dragging?.let { (it * dur).toLong() } ?: tvPos
    val times = if (st.durationMs > 0) ResumeRule.clock(shownPos) + " / " + ResumeRule.clock(st.durationMs) else ResumeRule.clock(shownPos)
    titleRow(if (more.v3) times else null)
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth()) {
        Slider(
            value = pos,
            onValueChange = {
                if (more.v3) {
                    val ms = (it * dur).toLong()
                    if (dragging == null) send(ControlRequest(app.ferry.core.cast.ControlV3.SCRUB, phase = app.ferry.core.cast.ControlV3.PHASE_START, positionMs = ms))
                    else more.sendLatest(ControlRequest(app.ferry.core.cast.ControlV3.SCRUB, phase = app.ferry.core.cast.ControlV3.PHASE_MOVE, positionMs = ms))
                }
                dragging = it
            },
            onValueChangeFinished = {
                dragging?.let {
                    val ms = (it * dur).toLong()
                    pending.set(ms)
                    if (more.v3) send(ControlRequest(app.ferry.core.cast.ControlV3.SCRUB, phase = app.ferry.core.cast.ControlV3.PHASE_END, positionMs = ms))
                    else send(ControlRequest(ControlRequest.SEEK_TO, positionMs = ms))
                }
                dragging = null
            },
            enabled = st.durationMs > 0,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = seekDesc }.testTag("ctl-slider"),
        )
        st.loop?.takeIf { st.durationMs > 0 }?.let { LoopMarks(it.aMs.toFloat() / dur, it.bMs.toFloat() / dur, Modifier.matchParentSize()) }
    }
    if (!more.v3) Text(times, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("remote-progress"))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconBtn("controller.back10", R.drawable.ic_replay_10, R.string.remote_back10, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.SEEK, deltaMs = -10_000)) }
        IconBtn("controller.prev", R.drawable.ic_skip_previous, R.string.remote_prev, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.PREV)) }
        IconBtn("controller.toggle", if (st.playing) R.drawable.ic_pause else R.drawable.ic_play_arrow, R.string.remote_toggle, Modifier.weight(1f)) {
            send(ControlRequest(ControlRequest.TOGGLE))
        }
        IconBtn("controller.next", R.drawable.ic_skip_next, R.string.remote_next, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.NEXT)) }
        IconBtn("controller.fwd10", R.drawable.ic_forward_10, R.string.remote_fwd10, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.SEEK, deltaMs = 10_000)) }
    }
    if (more.v3) MoreControls(st, more.open, more.onOpen, send, stop)
}

/** R24 / M235: amber A and B flags on the seek bar and the tinted segment between them (not draggable: B359). */
@Composable
private fun LoopMarks(a: Float, b: Float, modifier: Modifier) {
    val amber = app.ferry.ui.theme.FerryTokens.loop
    androidx.compose.foundation.Canvas(modifier.testTag("ctl-loop-marks")) {
        val inset = 10.dp.toPx() // the Slider's thumb radius: its track starts there
        val w = size.width - 2 * inset
        val y = size.height / 2
        val xa = inset + w * a.coerceIn(0f, 1f)
        val xb = inset + w * b.coerceIn(0f, 1f)
        drawRect(amber.copy(alpha = 0.45f), androidx.compose.ui.geometry.Offset(xa, y - 3.dp.toPx()), androidx.compose.ui.geometry.Size((xb - xa).coerceAtLeast(0f), 6.dp.toPx()))
        for (x in listOf(xa, xb)) drawRect(amber, androidx.compose.ui.geometry.Offset(x - 1.5.dp.toPx(), y - 12.dp.toPx()), androidx.compose.ui.geometry.Size(3.dp.toPx(), 24.dp.toPx()))
    }
}

@Composable
private fun PhotosCard(st: TvStateV2, send: (ControlRequest) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconBtn("controller.prev", R.drawable.ic_skip_previous, R.string.remote_prev, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.PREV)) }
        IconBtn("controller.toggle", if (st.playing) R.drawable.ic_pause else R.drawable.ic_play_arrow, R.string.remote_toggle, Modifier.weight(1f)) {
            send(ControlRequest(ControlRequest.TOGGLE))
        }
        IconBtn("controller.next", R.drawable.ic_skip_next, R.string.remote_next, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.NEXT)) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val now = CastStateMapper.intervalChoice(st.intervalMs)
        for (sec in CastStateMapper.INTERVALS_S) {
            val label = stringResource(R.string.remote_interval_s, sec)
            FerryChip(
                selected = sec == now,
                onClick = onClickLogged("controller.interval_$sec") { send(ControlRequest(ControlRequest.INTERVAL, intervalMs = sec * 1000L)) },
                label = label,
                modifier = Modifier.semantics { contentDescription = label },
            )
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.ctl_shuffle), Modifier.weight(1f))
        Switch(st.shuffle, onCheckedChange = { on -> app.ferry.ui.common.TapLog.tap("controller.shuffle"); send(ControlRequest(ControlRequest.SHUFFLE, on = on)) }, modifier = Modifier.testTag("ctl-shuffle"))
        // CO10 (Ph28b): no Date switch when no photo on show has a date (`date_available: false`; absent = older TV).
        if (st.dateAvailable != false) {
            Spacer(Modifier.width(16.dp))
            Text(stringResource(R.string.ctl_date), Modifier.weight(1f))
            Switch(st.dateLine, onCheckedChange = { on -> app.ferry.ui.common.TapLog.tap("controller.date_line"); send(ControlRequest(ControlRequest.DATE_LINE, on = on)) }, modifier = Modifier.testTag("ctl-date"))
        }
    }
}

@Composable
private fun DocCard(st: TvStateV2, send: (ControlRequest) -> Unit, v3: Boolean) {
    Text(st.title ?: "", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        // 2.3 (D§8.6): a page is a page, also while the TV's reading bar is open (there the arrow keys move in the bar).
        fun turn(next: Boolean) = send(if (v3) ControlRequest(if (next) ControlRequest.NEXT else ControlRequest.PREV) else ControlRequest(ControlRequest.KEY, key = if (next) "right" else "left"))
        PageBtn("controller.page_prev", R.string.ctl_doc_page_prev, R.string.ctl_page_prev, Modifier.weight(1f)) { turn(false) }
        Text(docPlace(st), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("ctl-page"))
        PageBtn("controller.page_next", R.string.ctl_doc_page_next, R.string.ctl_page_next, Modifier.weight(1f)) { turn(true) }
    }
    if (v3) {
        OutlinedButton(onClick = onClickLogged("controller.reading_menu") { send(ControlRequest(ControlRequest.KEY, key = "ok")) }, modifier = Modifier.fillMaxWidth().testTag("ctl-reading-menu")) {
            Text(stringResource(R.string.ctl_doc_menu))
        }
    }
    if (st.zoom.zoomable && !v3) ZoomRow(send) // v3: the Zoom | Volume control below the card
}

/** "5 of 24 · 34 %": the page of the chapter and how far the whole book is; a PDF only its page. */
@Composable
private fun docPlace(st: TvStateV2): String {
    val p = st.page
    val pct = st.book?.percent
    return when {
        p != null && pct != null -> stringResource(R.string.ctl_doc_place, p.n, p.of, pct)
        p != null -> stringResource(R.string.ctl_doc_pages, p.n, p.of)
        pct != null -> stringResource(R.string.ctl_doc_percent, pct)
        else -> ""
    }
}

@Composable
private fun PageBtn(id: String, label: Int, desc: Int, modifier: Modifier, onClick: () -> Unit) {
    val d = stringResource(desc)
    // Little room at the sides: three things share a line of 304 dp on a small phone.
    androidx.compose.material3.FilledTonalButton(
        onClick = onClickLogged(id, onClick), modifier = modifier.heightIn(min = 52.dp).semantics { contentDescription = d },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
    ) { Text(stringResource(label), maxLines = 1) }
}

/** − · Fit · + for any zoomable screen (design §2, R8). */
@Composable
private fun ZoomRow(send: (ControlRequest) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextBtn("controller.zoom_out", "−", R.string.ctl_zoom_out, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.ZOOM, zoom = "out")) }
        TextBtn("controller.zoom_fit", null, R.string.ctl_zoom_fit, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.ZOOM, zoom = "fit")) }
        TextBtn("controller.zoom_in", "+", R.string.ctl_zoom_in, Modifier.weight(1f)) { send(ControlRequest(ControlRequest.ZOOM, zoom = "in")) }
    }
}

/** Volume: − level + and mute (hidden when the TV's volume is fixed, M13). */
@Composable
private fun VolumeRow(st: TvStateV2, send: (ControlRequest) -> Unit) {
    val v = st.volume ?: return
    Row(Modifier.fillMaxWidth().testTag("ctl-volume"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.ctl_volume), style = MaterialTheme.typography.labelLarge)
        TextBtn("controller.volume_down", "−", R.string.ctl_vol_down, Modifier) { send(ControlRequest(ControlRequest.VOLUME, volume = "down")) }
        Text(if (v.muted) "—" else "${v.level}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("ctl-volume-level"))
        TextBtn("controller.volume_up", "+", R.string.ctl_vol_up, Modifier) { send(ControlRequest(ControlRequest.VOLUME, volume = "up")) }
        TextButton(onClick = onClickLogged("controller.mute") { send(ControlRequest(ControlRequest.VOLUME, volume = if (v.muted) "unmute" else "mute")) }) {
            Text(stringResource(if (v.muted) R.string.ctl_unmute else R.string.ctl_mute))
        }
    }
}

/** The TV's focused text field (design §2): typing sends `text` (debounced 300 ms [PO16e]); Done sends it with submit. */
@Composable
private fun TextFieldRow(field: Pair<String, String>, send: (ControlRequest) -> Unit) {
    var text by remember(field.first) { mutableStateOf(field.second) }
    var sent by remember(field.first) { mutableStateOf(field.second) }
    LaunchedEffect(text) {
        delay(300)
        if (text != sent) {
            sent = text
            send(ControlRequest(ControlRequest.TEXT, text = text, submit = false))
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(ControlRequest.MAX_TEXT_SEND) },
        label = { Text(field.first) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            app.ferry.ui.common.TapLog.tap("controller.text_done")
            sent = text
            send(ControlRequest(ControlRequest.TEXT, text = text, submit = true))
        }),
        // A hardware Enter (or the test's) does what Done does.
        modifier = Modifier.fillMaxWidth().testTag("ctl-text").onPreviewKeyEvent { e ->
            if (e.key == Key.Enter && e.type == KeyEventType.KeyUp) {
                app.ferry.ui.common.TapLog.tap("controller.text_done")
                sent = text
                send(ControlRequest(ControlRequest.TEXT, text = text, submit = true))
                true
            } else {
                e.key == Key.Enter
            }
        },
    )
}

@Composable
private fun IconBtn(id: String, icon: Int, desc: Int, modifier: Modifier, onClick: () -> Unit) {
    val d = stringResource(desc)
    Button(onClick = onClickLogged(id, onClick), modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = d },
        contentPadding = ButtonDefaults.TextButtonContentPadding) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(26.dp))
    }
}

@Composable
private fun TextBtn(id: String, symbol: String?, desc: Int, modifier: Modifier, onClick: () -> Unit) {
    val d = stringResource(desc)
    OutlinedButton(onClick = onClickLogged(id, onClick), modifier = modifier.heightIn(min = 44.dp).semantics { contentDescription = d },
        contentPadding = ButtonDefaults.TextButtonContentPadding) {
        Text(symbol ?: d, style = MaterialTheme.typography.titleMedium)
    }
}

/** U7: "4K — too large for this TV" before a cast of such videos, with Play anyway (allowed); shown over the picker. */
@Composable
fun TooLargeDialog(castVm: CastViewModel) {
    val big by castVm.tooLarge.collectAsState()
    if (big.isEmpty()) return
    app.ferry.ui.overlay.FerryOverlay(
        name = "too_large",
        title = stringResource(R.string.cast_too_large),
        body = stringResource(R.string.cast_too_large_text),
        buttons = listOf(
            app.ferry.ui.overlay.OverlayButton("too_large.play_anyway", stringResource(R.string.cast_play_anyway), choice = "play_anyway") { castVm.playAnyway() },
            app.ferry.ui.overlay.OverlayButton("too_large.cancel", stringResource(R.string.cancel), choice = "cancel") { castVm.cancelTooLarge() },
        ),
        dismiss = { castVm.cancelTooLarge() },
    )
}

/** B7 (CS209, CO204, V6): the next cast or copy would end the one that runs: asked first, over every phone screen. */
@Composable
fun ReplaceDialog(castVm: CastViewModel) {
    val r = castVm.replace.collectAsState().value ?: return
    app.ferry.ui.overlay.FerryOverlay(
        name = "cast_replace",
        title = stringResource(if (r.copyRuns) R.string.replace_copy_title else R.string.replace_cast_title),
        body = stringResource(if (r.copyRuns) R.string.replace_copy_text else R.string.replace_cast_text),
        buttons = listOf(
            app.ferry.ui.overlay.OverlayButton("cast_replace.keep", stringResource(if (r.copyRuns) R.string.replace_copy_keep else R.string.replace_cast_keep), choice = "keep", tag = "replace-keep") { castVm.answerReplace(false) },
            app.ferry.ui.overlay.OverlayButton("cast_replace.go", stringResource(if (r.copyRuns) R.string.replace_copy_go else R.string.replace_cast_go), choice = "go", tag = "replace-go") { castVm.answerReplace(true) },
        ),
        dismiss = { castVm.answerReplace(false) },
    )
}

/**
 * Ph29c (R25; design §5.2.1, §5.4, M242): while the TV reports `foreground:false` the banner replaces the card, the
 * Zoom | Volume control and the pad: "Open Ferry on the TV" sends `front`. A TV that answered `blocked` once gets the
 * remote steps once (remembered per TV), later the banner without a button; no answer → "Open Ferry on the TV once".
 */
@Composable
private fun FrontBanner(vm: ControllerViewModel, notInFront: Boolean) {
    val fn by vm.frontNote.collectAsState()
    val busy by vm.frontBusy.collectAsState()
    when (fn) {
        app.ferry.core.cast.FrontNote.BlockedOnce -> {
            Card(Modifier.fillMaxWidth().testTag("ctl-front-blocked")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.front_blocked_once), style = MaterialTheme.typography.bodyLarge)
                    FerryTonalButton(onClick = onClickLogged("controller.front_blocked_ok") {
                        vm.frontNote.value = app.ferry.core.cast.FrontNote.BlockedBanner
                    }) { Text(stringResource(R.string.front_ok_button)) }
                }
            }
            return
        }
        app.ferry.core.cast.FrontNote.NoAnswer -> if (notInFront || vm.state.value == null) {
            Text(stringResource(R.string.front_no_answer), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("ctl-front-no-answer"))
        }
        else -> {}
    }
    if (!notInFront) return
    val shown = app.ferry.core.cast.FrontMessages.banner(false, vm.blockedBefore())
    Card(Modifier.fillMaxWidth().testTag("ctl-front-banner")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (shown == app.ferry.core.cast.FrontNote.BlockedBanner) {
                Text(stringResource(R.string.front_blocked_banner), style = MaterialTheme.typography.bodyLarge)
            } else {
                Text(stringResource(R.string.front_banner), style = MaterialTheme.typography.bodyLarge)
                FerryTonalButton(
                    onClick = onClickLogged("controller.front") { vm.openOnTv() },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag("ctl-front"),
                ) { Text(stringResource(if (busy) R.string.front_opening else R.string.front_button)) }
            }
        }
    }
}

/**
 * Ph32 (M2, design §6.6, M242, [PO209]): "Update Ferry on the TV" when the TV's Ferry is older than this phone's. A TV
 * that takes `install` gets this phone's own APK (checked on the TV, then its installer: the remote confirms); an
 * older TV (2.1, or 2.2 before Ph32) gets the honest text how to update it from the PC instead.
 */
@Composable
private fun UpdateTvRow(castVm: CastViewModel, tv: TvChoice?, st: TvStateV2) {
    val ctx = LocalContext.current
    var msg by remember { mutableStateOf<Int?>(null) }
    FerryTonalButton(
        onClick = onClickLogged("controller.update_tv") {
            msg = when {
                tv == null -> null
                app.ferry.core.cast.TvFeatures.installAnswer(st) != app.ferry.core.cast.TvFeatures.Answer.Go -> R.string.tv_update_old_tv
                else -> {
                    castVm.choose(tv)
                    if (castVm.startInstall(ctx)) null else R.string.tv_update_split
                }
            }
        },
        modifier = Modifier.fillMaxWidth().testTag("ctl-update-tv"),
    ) { Text(stringResource(R.string.tv_update_button)) }
    msg?.let {
        val text = stringResource(it)
        LogError(text)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ctl-update-tv-note"))
    }
}

/** Ph32 (M2): how a copy / Ferry update to the TV goes ("Copying a.pdf to the TV… 40 %", done, or why not). */
@Composable
private fun CopyLine(s: app.ferry.cast.CastSession) {
    val install = s.kind == app.ferry.core.model.CopyInfo.INSTALL
    val cp = s.copy
    val name = cp?.name ?: ""
    val pct = if (cp != null && cp.size > 0) "${(cp.got * 100 / cp.size).coerceIn(0, 100)} %" else ""
    val many = !install && s.count > 1 // 2.3 Ph50: Send to a TV that still has 2.2
    val text = when {
        many && s.phase != CastPhase.Ended -> stringResource(R.string.copy_running_n, minOf(s.copied + 1, s.count), s.count, name, pct)
        many && s.problem == null && cp?.state == app.ferry.core.model.CopyInfo.OK -> pluralStringResource(R.plurals.copy_done_n, s.count, s.count)
        s.phase != CastPhase.Ended -> if (install) stringResource(R.string.tv_update_sending, pct) else stringResource(R.string.copy_running, name, pct)
        s.problem == app.ferry.cast.CastProblem.OldTv -> stringResource(if (install) R.string.tv_update_old_tv else R.string.copy_old_tv)
        cp?.state == app.ferry.core.model.CopyInfo.OK -> stringResource(R.string.copy_done, name)
        cp?.state == app.ferry.core.model.CopyInfo.INSTALLER -> stringResource(R.string.tv_update_press_ok)
        cp?.state == app.ferry.core.model.CopyInfo.NOT_FERRY -> stringResource(R.string.tv_update_not_ferry)
        cp?.why == "too_big" -> stringResource(R.string.copy_too_big)
        cp?.why == "disk" -> stringResource(R.string.copy_no_room, name)
        s.problem == app.ferry.cast.CastProblem.LostTv -> stringResource(R.string.cast_lost_tv)
        s.problem == app.ferry.cast.CastProblem.NotInFront -> stringResource(R.string.ctl_not_foreground)
        else -> stringResource(R.string.copy_failed, name.ifEmpty { "it" })
    }
    val part = if (many && s.phase == CastPhase.Ended && s.problem != null && s.problem != app.ferry.cast.CastProblem.OldTv) stringResource(R.string.copy_part, s.copied, s.count) + " " else ""
    if (s.phase == CastPhase.Ended && s.problem != null) LogError(part + text)
    Text(part + text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("ctl-copy"))
}

/** M3 (Ph32, design §6.6): "TV: Living room ▾" when more than one TV answered; the pick is the default from now on. */
@Composable
private fun TvChooserChip(castVm: CastViewModel, tv: TvChoice?) {
    val others by castVm.others.collectAsState()
    if (!app.ferry.core.discovery.ChooserDefault.showsChooser(others)) return
    var open by remember { mutableStateOf(false) }
    app.ferry.ui.common.FerryChip(
        selected = false,
        onClick = onClickLogged("controller.choose_tv") { open = true },
        label = stringResource(R.string.choose_tv_chip, tv?.name ?: "?") + " ▾",
        modifier = Modifier.testTag("tv-chooser-chip"),
    )
    if (open) {
        val labels = app.ferry.core.discovery.ChooserDefault.labels(others, { it.name }, { it.hp.host })
        app.ferry.ui.phone.ChooserOverlay(
            "tv_chooser", stringResource(R.string.choose_tv_title), labels, current = labels.getOrNull(others.indexOfFirst { it.hp == tv?.hp }),
            onPick = { i -> castVm.choose(others[i]) }, onClose = { open = false },
        )
    }
}
