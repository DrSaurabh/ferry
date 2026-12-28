package app.ferry.ui.tv

import app.ferry.ui.common.onClickLogged
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.model.CastRequest
import app.ferry.core.cast.ControlV3
import app.ferry.core.cast.SpeedRules
import app.ferry.core.model.PlaylistInfo
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import app.ferry.player.ResumeRule
import app.ferry.ui.common.requestFocusSoon
import app.ferry.ui.common.tvFocusRing
import app.ferry.ui.nav.Screen
import kotlinx.coroutines.delay
import app.ferry.ui.theme.FerryTokens
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton

/**
 * The TV video player (design §5.2 [T2], plan §4.10): [PlayerHost] (shared OkHttp client, retry policy, buffers)
 * shown in a media3 `PlayerView` whose controller is **display-only** (never focusable, descendants blocked) [A12].
 * The remote's keys come through [TvKeys] (B74): OK / Play-Pause toggle, Play, Pause; Left/Right −10/+10 s;
 * Rewind / Fast-forward −30/+30 s (held keys repeat); Up (and every handled key) shows the controller; Back saves
 * the position and returns to Home. Resume [A12] (B14 since 2.2): the position is saved every 10 s and on every stop; a video opened
 * again more than 30 s in and more than 30 s before its end first asks "Resume from 12:34" / "Start over", with
 * the focus on Resume so one OK continues.
 */
@OptIn(UnstableApi::class)
@Composable
fun TvPlayerScreen(
    s: Screen.TvPlayer,
    publish: Boolean = true,
    menu: TvMenuKind = TvMenuKind.VIDEO,
    position: Pair<Int, Int> = 0 to 1,
    onSkip: ((next: Boolean) -> Unit)? = null,
    badge: String? = null,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val host = remember(s) { PlayerHost(ctx, s.url, s.name) }
    val offer = remember(s) {
        s.resumeKey?.let { AppGraph.resume.get(it) }?.takeIf { ResumeRule.offer(it.posMs, it.durMs) }
    }
    var asking by remember(s) { mutableStateOf(offer != null) }
    var view by remember { mutableStateOf<PlayerView?>(null) }
    var controls by remember { mutableStateOf(false) }
    val message by host.message.collectAsState()
    // Ph17a (design §3, T7, R8): zoom of the video view; Menu › Zoom (remote) or the phone's `zoom`.
    val zoom = remember(host) { TvZoom("tv_player") }
    zoom.Shown()
    // Ph29a (M228, R23, R24): Frame by frame, Speed (←/→ in its row), Loop set start / set end / clear.
    val speedNow by host.speed.collectAsState()
    val loopSet by host.loopSet.collectAsState()
    val speedText = stringResource(R.string.tv_menu_play_speed_value, SpeedRules.label(speedNow))
    val loopStartText = stringResource(R.string.tv_menu_loop_start)
    val loopEndText = stringResource(R.string.tv_menu_loop_end)
    val tooShort = stringResource(R.string.tv_loop_too_short)
    var loopNote by remember(host) { mutableIntStateOf(0) }
    TvMenu.Items(
        if (menu == TvMenuKind.CAST) "tv_cast" else "tv_player", menu,
        label = { item ->
            when (item) {
                TvMenuItem.PLAY_SPEED -> speedText
                TvMenuItem.LOOP_START -> loopSet.first?.let { "$loopStartText · ${ResumeRule.clock(it)}" }
                TvMenuItem.LOOP_END -> loopSet.second?.let { "$loopEndText · ${ResumeRule.clock(it)}" }
                else -> null
            }
        },
        adjust = { item, dir ->
            if (item == TvMenuItem.PLAY_SPEED) host.setSpeed(SpeedRules.step(host.speed.value, dir), "remote")
            item == TvMenuItem.PLAY_SPEED
        },
    ) { item ->
        when (item) {
            TvMenuItem.ZOOM -> zoom.enterMode("remote")
            TvMenuItem.FRAME -> host.enterFrameMode("remote")
            TvMenuItem.PLAY_SPEED -> host.setSpeed(SpeedRules.step(host.speed.value, 1).let { if (it == host.speed.value) ControlV3.SPEEDS.first() else it }, "remote")
            TvMenuItem.LOOP_START -> if (host.loopOp(ControlV3.LOOP_SET_A) != null) loopNote++
            TvMenuItem.LOOP_END -> if (host.loopOp(ControlV3.LOOP_SET_B) != null) loopNote++
            TvMenuItem.LOOP_CLEAR -> host.loopOp(ControlV3.LOOP_CLEAR)
            else -> {}
        }
    }
    LaunchedEffect(host) {
        while (true) { // view and picture sizes for the zoom's pan limits (the content frame is the fitted picture)
            view?.let { v ->
                val frame = v.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame)
                if (frame != null) zoom.setSizes(v.width.toFloat(), v.height.toFloat(), frame.width.toFloat(), frame.height.toFloat())
            }
            delay(500)
        }
    }

    // B14 (Ph28b): saved on every stop (pause, error, Back, next/prev, cast replaced, ON_STOP) and every 10 s while
    // playing; cleared when the video ended or ≥ 95 % was watched ([ResumeRule.keepAfterStop]).
    fun savePosition(why: String) {
        val key = s.resumeKey ?: return
        if (asking) return // nothing watched yet: keep the saved position
        val p = host.player
        val dur = p.duration.takeIf { it != C.TIME_UNSET } ?: -1
        val pos = p.currentPosition
        if (!ResumeRule.keepAfterStop(p.playbackState == Player.STATE_ENDED, pos, dur)) {
            if (AppGraph.resume.get(key) != null) AppGraph.detailed("play", "event" to "resume_cleared", "why" to why)
            AppGraph.resume.remove(key)
        } else if (p.playbackState != Player.STATE_IDLE || pos > 0) {
            AppGraph.resume.save(key, pos, dur, item = if (s.url.startsWith("file:") || TvLook.fromAnother(s.url)) null else ResumeRule.Item(s.name, ResumeRule.pathOf(s.url))) // 2.3 Ph53: a file of the TV's own isn't in the Continue row
            AppGraph.detailed("play", "event" to "resume_saved", "why" to why, "pos" to pos)
        }
    }

    fun answerResume(via: String) { // B14: OK / Play on the remote, play / toggle from the phone = Resume
        if (!asking) return
        asking = false
        app.ferry.ui.common.logDialog("tv_resume", "resume")
        AppGraph.log("player", "resume from ${offer?.posMs?.div(1000)} s ($via)")
        host.player.play()
    }

    DisposableEffect(host) {
        // With a resume question the video is loaded at the saved position but waits for the answer.
        host.prepare(offer?.posMs ?: 0, autoPlay = offer == null)
        TvPlayerState.host = host
        TvPlayerState.resumeOffer = offer?.posMs
        onDispose {
            TvPlayerState.closedAtMs = host.player.currentPosition
            savePosition("close")
            AppGraph.log("player", "closed ${TvLook.logName(s.name, s.url) ?: "a video"} at ${host.player.currentPosition / 1000} s")
            AppGraph.event("play", "event" to "stop", "pos" to host.player.currentPosition, "dropped" to host.dropped.get())
            TvPlayerState.host = null
            TvPlayerState.resumeOffer = null
            TvPlayerState.resumeFocused = false
            host.release()
        }
    }
    // A7 (CO21, V8): Home on the remote stops the picture; the video must not play on behind the launcher.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        host.player.pause()
        savePosition("stop")
    }
    LaunchedEffect(host) {
        while (true) {
            delay(ResumeRule.TICK_MS)
            if (host.player.isPlaying) savePosition("tick")
        }
    }
    // B14: a pause, the end or an error (playing → not playing) saves at once.
    LaunchedEffect(host) {
        var was = false
        host.playing.collect { now ->
            if (was && !now) savePosition(if (host.message.value != null) "error" else "pause")
            was = now
        }
    }
    // 2.1 (CP118, H64): the phone's playback actions, for an outbox video as for a cast.
    ControlBus.Accept(*ControlBus.PLAYER, ControlRequest.ZOOM)
    LaunchedEffect(host) {
        ControlBus.requests.collect { c ->
            if (asking && ResumeRule.answersResume(c.action)) { answerResume("phone"); return@collect } // B14
            when (c.action) {
                ControlRequest.ZOOM -> { zoom.control(c); return@collect }
                ControlRequest.TOGGLE -> host.toggle()
                ControlRequest.PLAY -> host.player.play()
                ControlRequest.PAUSE -> host.player.pause()
                ControlRequest.SEEK -> host.seekBy(c.deltaMs ?: 0L)
                ControlRequest.SEEK_TO -> host.userSeekTo(c.positionMs ?: 0L)
                else -> return@collect
            }
            view?.showController()
        }
    }
    // State v2 (design §1.3): an outbox video (a cast's state comes from the cast screen).
    if (publish) {
        DisposableEffect(host) { onDispose { TvStates.hub.clear("player") } }
        LaunchedEffect(host) {
            while (true) {
                val p = host.player
                val dur = p.duration.let { if (it == C.TIME_UNSET || it < 0) 0L else it }
                TvStates.hub.publish(
                    "player",
                    TvStateV2(
                        screen = TvStateV2.SCREEN_PLAYER, kind = CastRequest.VIDEO, source = TvStateV2.SOURCE_PC, title = s.name,
                        index = position.first, count = position.second, playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED,
                        positionMs = p.currentPosition.coerceAtLeast(0), durationMs = dur, zoom = zoom.info(),
                        playlist = PlaylistInfo(position.first, position.second), // state v3 (B17)
                    ),
                )
                delay(500)
            }
        }
    }
    val isPlaying by host.playing.collectAsState()
    KeepScreenOn.Pinned(active = isPlaying) // paused / ended: the 30-minute rule (audit O4)
    val frameMode by host.frameMode.collectAsState()
    BackHandler { // zoom mode → Back leaves it, keeping the zoom; frame mode → Back leaves it (M228)
        when {
            zoom.mode -> zoom.leaveMode()
            host.frameMode.value -> host.leaveFrameMode("back")
            else -> onBack()
        }
    }

    fun show() {
        view?.showController()
    }
    TvKeys.Handle { e ->
        val down = e.action == KeyEvent.ACTION_DOWN
        val first = down && e.repeatCount == 0
        val code = e.keyCode
        when {
            zoom.key(e) -> true // zoom mode: arrows pan, ⏪/⏩ zoom, OK fit
            // M228: frame mode — ←/→ one frame (held keys keep stepping, one queued), Play / OK leaves it and plays.
            frameMode && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) -> {
                if (down) { host.frame(if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1, "remote"); show() }
                true
            }
            frameMode && (TvKeys.isOk(code) || code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) -> {
                if (first) { host.leaveFrameMode("play"); host.player.play(); show() }
                true
            }
            TvKeys.isOk(code) || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { if (first) { host.toggle(); show() }; true }
            code == KeyEvent.KEYCODE_MEDIA_PLAY -> { if (first) { host.player.play(); show() }; true }
            code == KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (first) { host.player.pause(); show() }; true }
            code == KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) { host.seekBy(-10_000); show() }; true }
            code == KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) { host.seekBy(10_000); show() }; true }
            code == KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) { host.seekBy(-30_000); show() }; true }
            code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) { host.seekBy(30_000); show() }; true }
            code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) show(); true }
            // B17 (Ph28a): ⏮/⏭ on the remote move in the playlist (a lone video: "First video" / "Last video" too).
            onSkip != null && code == KeyEvent.KEYCODE_MEDIA_NEXT -> { if (first) { onSkip(true); show() }; true }
            onSkip != null && code == KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (first) { onSkip(false); show() }; true }
            else -> false
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds().testTag("tv-player")) {
        AndroidView(
            factory = { c ->
                // TextureView (H67): portrait videos upright, and the picture can be scaled (M16).
                (LayoutInflater.from(c).inflate(R.layout.tv_player_view, null, false) as PlayerView).apply {
                    removeSettings(this)
                    player = host.player
                    useController = true
                    controllerAutoShow = true
                    controllerShowTimeoutMs = 3_000
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShowSubtitleButton(false)
                    // Display-only controller [A12]: the screen handles the keys; nothing in here takes focus.
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
                        controls = v == android.view.View.VISIBLE
                        TvPlayerState.controllerVisible = controls
                    })
                    view = this
                    host.view = this
                }
            },
            update = { v ->
                // M16: zoom / pan on the picture's frame inside the PlayerView (which clips it); the controller stays.
                v.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame)?.apply {
                    scaleX = zoom.state.scale
                    scaleY = zoom.state.scale
                    translationX = zoom.state.offsetX
                    translationY = zoom.state.offsetY
                }
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )
        if (controls) {
            Text(
                s.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 48.dp, vertical = 27.dp)
                    .background(FerryTokens.scrim, FerryTokens.shapeXs).padding(8.dp),
            )
        }
        ZoomBadge(zoom)
        PlayerV3Badges(host, loopNote, tooShort)
        badge?.let { // B17: "First video" / "Last video" at the ends of the playlist
            Text(
                it,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.TopCenter).padding(vertical = 27.dp)
                    .background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(16.dp).testTag("tv-playlist-badge"),
            )
        }
        message?.let {
            Text(
                it,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.Center).background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(24.dp).testTag("tv-player-message"),
            )
        }
    }

    if (asking && offer != null) {
        ResumeDialog(
            posMs = offer.posMs,
            onResume = {
                asking = false
                AppGraph.log("player", "resume from ${offer.posMs / 1000} s")
                host.player.play()
            },
            onPlayKey = { answerResume("remote") },
            onStartOver = {
                asking = false
                AppGraph.log("player", "start over")
                host.player.seekTo(0)
                host.player.play()
            },
            onDismiss = onBack,
        )
    }
}

/**
 * Ph28a (B17, design §5.6): a video started from a list (the outbox Videos row, the phone's `open`) plays in that
 * list — ⏮/⏭ from the remote and the phone's `next`/`prev` move in it ([Playlist]); at the ends nothing changes and
 * the badge says "First video" / "Last video". Each video is its own [TvPlayerScreen] (its resume key; leaving one
 * saves its position, B14). Back leaves the whole list. Shared with the cast player ([PlaylistControl]).
 */
@Composable
fun TvPlaylistPlayer(s: Screen.TvPlayer, onBack: () -> Unit) {
    val list = s.list.ifEmpty { listOf(PlayItem(s.name, s.url, s.resumeKey)) }
    var index by remember(s) { mutableIntStateOf(Playlist.startIndex(s.index, list.size)) }
    val control = PlaylistControl.rememberControl(s, list.size, { index }) { index = it }
    val item = list[index]
    key(index) {
        val screen = remember { Screen.TvPlayer(item.name, item.url, item.resumeKey) }
        TvPlayerScreen(screen, position = index to list.size, onSkip = { control.skip(it, "remote") }, badge = control.badge, onBack = onBack)
    }
}

/**
 * B17: the ⏮/⏭ logic around a player — the phone's `next`/`prev` (ControlBus) and the remote's media keys (via
 * [skip]), the end badge for [FerryTokens.badgeHoldMs]. [index] reads the current item, [go] plays another one.
 */
class PlaylistControl private constructor(private val count: Int, private val index: () -> Int, private val go: (Int) -> Unit) {
    var badge by mutableStateOf<String?>(null)
        private set
    private var tick by mutableIntStateOf(0)
    internal var firstText = ""
    internal var lastText = ""

    fun skip(next: Boolean, via: String) {
        val i = index()
        val pos = TvPlayerState.host?.player?.currentPosition ?: 0L
        when (val m = if (next) Playlist.next(i, count) else Playlist.prev(i, pos)) {
            is Playlist.Move.To -> {
                AppGraph.log("player", "${if (next) "next" else "previous"} ($via): ${m.index + 1} of $count")
                go(m.index)
            }
            Playlist.Move.Restart -> TvPlayerState.host?.player?.seekTo(0)
            Playlist.Move.First -> { badge = firstText; tick++ }
            Playlist.Move.Last -> { badge = lastText; tick++ }
        }
        TvPlayerState.playlistBadge = badge
    }

    companion object {
        @Composable
        fun rememberControl(owner: Any, count: Int, index: () -> Int, go: (Int) -> Unit): PlaylistControl {
            val c = androidx.compose.runtime.remember(owner) { PlaylistControl(count, index, go) }
            c.firstText = stringResource(R.string.tv_first_video)
            c.lastText = stringResource(R.string.tv_last_video)
            LaunchedEffect(c, c.tick) {
                if (c.badge != null) {
                    delay(FerryTokens.badgeHoldMs)
                    c.badge = null
                    TvPlayerState.playlistBadge = null
                }
            }
            ControlBus.Accept(ControlRequest.NEXT, ControlRequest.PREV)
            LaunchedEffect(c) {
                ControlBus.requests.collect { r ->
                    when (r.action) { // toggle / play / pause / seek / seek_to: the player screen's own collector
                        ControlRequest.NEXT -> c.skip(true, "phone")
                        ControlRequest.PREV -> c.skip(false, "phone")
                    }
                }
            }
            return c
        }
    }
}

/**
 * U8, M24: the TV controller has no settings button (speed / tracks menus can't be reached with the remote, and the
 * controller is display-only). It is taken out of the view tree, so it can neither show nor take focus (B172).
 */
private fun removeSettings(v: PlayerView) {
    val b = v.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_settings) ?: return
    (b.parent as? ViewGroup)?.removeView(b)
}

/**
 * "Resume from 12:34" (focused first) / "Start over" (design §5.2 [A12]). Back leaves the player (M233: back to the
 * list, the saved position unchanged — `savePosition` keeps it while the question is open). In-window since 2.2.
 */
@Composable
private fun ResumeDialog(posMs: Long, onResume: () -> Unit, onPlayKey: () -> Unit, onStartOver: () -> Unit, onDismiss: () -> Unit) {
    app.ferry.ui.overlay.FerryOverlay(
        name = "tv_resume",
        title = null,
        body = null,
        buttons = listOf(
            app.ferry.ui.overlay.OverlayButton("tv_player.resume", stringResource(R.string.resume_from, ResumeRule.clock(posMs)), choice = "resume",
                tag = "tv-resume", onFocus = { TvPlayerState.resumeFocused = it }, onClick = onResume), // tap-id: tv_player.resume (FerryOverlay logs it)
            app.ferry.ui.overlay.OverlayButton("tv_player.start_over", stringResource(R.string.start_over), choice = "start_over", tag = "tv-start-over", onClick = onStartOver), // tap-id: tv_player.start_over
        ),
        dismiss = onDismiss,
        dismissChoice = "back",
        tag = "tv-resume-dialog",
        // B14 (Ph28b): the remote's Play / Play-Pause key answers Resume too (OK presses the focused button).
        onKey = { e ->
            val play = e.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY || e.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            if (play && e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) onPlayKey()
            play
        },
    )
}

/**
 * The player on screen. **Not only for tests** (audit O11): [host] is how a cast from the phone reaches the player
 * (`TvCastScreen` sends the phone's pause / seek through it and reads the state the phone polls). The other fields
 * are test evidence. Main thread for [player] calls.
 */
object TvPlayerState {
    /** The cast bridge (product code) and the tests' handle. */
    @Volatile var host: PlayerHost? = null
    val player get() = host?.player

    /** The saved position the resume question offers (null = no question). */
    @Volatile var resumeOffer: Long? = null
    @Volatile var resumeFocused = false
    @Volatile var controllerVisible = false
    /** B17: the "First video" / "Last video" badge on show (tests). */
    @Volatile var playlistBadge: String? = null
    /** Ph29a: the frame-mode hint, the speed chip and the loop chip on show (tests, tour). */
    @Volatile var frameBadge: String? = null
    @Volatile var speedChip: String? = null
    @Volatile var loopChip: String? = null
    /** Playback position when the player screen last closed (tests: what the resume store should hold). */
    @Volatile var closedAtMs: Long? = null
}

/**
 * Ph29a badges over the player (design §5.2.4, M228, mockup `tv-player`): frame mode's hint (with "…" while a step
 * takes > 400 ms), the speed badge for 2 s after a change and a small permanent chip while ≠ 1× (R23), the loop's
 * span while one is set and "The loop must be at least 1 second" for 2 s (R24).
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.PlayerV3Badges(host: PlayerHost, loopNote: Int, tooShort: String) {
    val frameMode by host.frameMode.collectAsState()
    val slow by host.stepSlow.collectAsState()
    val speed by host.speed.collectAsState()
    val tick by host.speedBadge.collectAsState()
    val loop by host.loopMarks.collectAsState()
    var bigSpeed by remember { mutableStateOf(false) }
    LaunchedEffect(tick) {
        if (tick == 0) return@LaunchedEffect
        bigSpeed = true
        delay(2_000)
        bigSpeed = false
    }
    var note by remember { mutableStateOf(false) }
    LaunchedEffect(loopNote) {
        if (loopNote == 0) return@LaunchedEffect
        note = true
        delay(2_000)
        note = false
    }
    val frameText = if (frameMode) stringResource(R.string.tv_frame_badge) + if (slow) "  …" else "" else null
    val loopText = loop?.let { stringResource(R.string.tv_loop_chip, ResumeRule.clock(it.aMs), ResumeRule.clock(it.bMs)) }
    DisposableEffect(frameText, speed, loopText) {
        TvPlayerState.frameBadge = frameText
        TvPlayerState.speedChip = if (SpeedRules.showChip(speed)) SpeedRules.label(speed) else null
        TvPlayerState.loopChip = loopText
        onDispose { TvPlayerState.frameBadge = null; TvPlayerState.speedChip = null; TvPlayerState.loopChip = null }
    }
    // mockup `tv-player`: the speed / loop chips sit top right, under the zoom badge
    val chip = listOfNotNull(if (SpeedRules.showChip(speed)) SpeedRules.label(speed) else null, loopText).joinToString("  ·  ")
    if (chip.isNotEmpty()) {
        Text(chip, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.align(Alignment.TopEnd).padding(start = 48.dp, end = 48.dp, top = 84.dp)
                .background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(10.dp).testTag("tv-player-chip"))
    }
    androidx.compose.foundation.layout.Column(
        Modifier.align(Alignment.BottomStart).padding(horizontal = 48.dp, vertical = 96.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
        frameText?.let {
            Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(10.dp).testTag("tv-frame-badge"))
        }
        if (note) {
            Text(tooShort, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(10.dp).testTag("tv-loop-note"))
        }
    }
    if (bigSpeed) {
        Text(SpeedRules.label(speed), style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.align(Alignment.Center).background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(24.dp).testTag("tv-speed-badge"))
    }
}
