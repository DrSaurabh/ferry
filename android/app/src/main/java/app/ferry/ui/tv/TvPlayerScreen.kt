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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
 * the position and returns to Home. Resume [A12]: the position is saved every 5 s and on leaving; a video opened
 * again more than 30 s in and more than 30 s before its end first asks "Resume from 12:34" / "Start over", with
 * the focus on Resume so one OK continues.
 */
@OptIn(UnstableApi::class)
@Composable
fun TvPlayerScreen(s: Screen.TvPlayer, publish: Boolean = true, menu: TvMenuKind = TvMenuKind.VIDEO, onBack: () -> Unit) {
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
    TvMenu.Items(if (menu == TvMenuKind.CAST) "tv_cast" else "tv_player", menu) { item ->
        if (item == TvMenuItem.ZOOM) zoom.enterMode("remote")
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

    fun savePosition() {
        val key = s.resumeKey ?: return
        if (asking) return // nothing watched yet: keep the saved position
        val p = host.player
        if (p.playbackState == Player.STATE_ENDED) {
            AppGraph.resume.remove(key)
        } else if (p.playbackState != Player.STATE_IDLE || p.currentPosition > 0) {
            AppGraph.resume.save(key, p.currentPosition, p.duration.takeIf { it != C.TIME_UNSET } ?: -1)
        }
    }

    DisposableEffect(host) {
        // With a resume question the video is loaded at the saved position but waits for the answer.
        host.prepare(offer?.posMs ?: 0, autoPlay = offer == null)
        TvPlayerState.host = host
        TvPlayerState.resumeOffer = offer?.posMs
        onDispose {
            TvPlayerState.closedAtMs = host.player.currentPosition
            savePosition()
            AppGraph.log("player", "closed ${s.name} at ${host.player.currentPosition / 1000} s")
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
        savePosition()
    }
    LaunchedEffect(host) {
        while (true) {
            delay(5_000)
            if (host.player.isPlaying) savePosition()
        }
    }
    // 2.1 (CP118, H64): the phone's playback actions, for an outbox video as for a cast.
    ControlBus.Accept(*ControlBus.PLAYER, ControlRequest.ZOOM)
    LaunchedEffect(host) {
        ControlBus.requests.collect { c ->
            when (c.action) {
                ControlRequest.ZOOM -> { zoom.control(c); return@collect }
                ControlRequest.TOGGLE -> host.toggle()
                ControlRequest.PLAY -> host.player.play()
                ControlRequest.PAUSE -> host.player.pause()
                ControlRequest.SEEK -> host.seekBy(c.deltaMs ?: 0L)
                ControlRequest.SEEK_TO -> host.player.seekTo(c.positionMs ?: 0L)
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
                        index = 0, count = 1, playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED,
                        positionMs = p.currentPosition.coerceAtLeast(0), durationMs = dur, zoom = zoom.info(),
                    ),
                )
                delay(500)
            }
        }
    }
    val isPlaying by host.playing.collectAsState()
    KeepScreenOn.Pinned(active = isPlaying) // paused / ended: the 30-minute rule (audit O4)
    BackHandler { if (zoom.mode) zoom.leaveMode() else onBack() } // zoom mode → Back leaves it, keeping the zoom

    fun show() {
        view?.showController()
    }
    TvKeys.Handle { e ->
        val down = e.action == KeyEvent.ACTION_DOWN
        val first = down && e.repeatCount == 0
        val code = e.keyCode
        when {
            zoom.key(e) -> true // zoom mode: arrows pan, ⏪/⏩ zoom, OK fit
            TvKeys.isOk(code) || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { if (first) { host.toggle(); show() }; true }
            code == KeyEvent.KEYCODE_MEDIA_PLAY -> { if (first) { host.player.play(); show() }; true }
            code == KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (first) { host.player.pause(); show() }; true }
            code == KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) { host.seekBy(-10_000); show() }; true }
            code == KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) { host.seekBy(10_000); show() }; true }
            code == KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) { host.seekBy(-30_000); show() }; true }
            code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) { host.seekBy(30_000); show() }; true }
            code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) show(); true }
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
 * U8, M24: the TV controller has no settings button (speed / tracks menus can't be reached with the remote, and the
 * controller is display-only). It is taken out of the view tree, so it can neither show nor take focus (B172).
 */
private fun removeSettings(v: PlayerView) {
    val b = v.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_settings) ?: return
    (b.parent as? ViewGroup)?.removeView(b)
}

/** "Resume from 12:34" (focused first) / "Start over" (design §5.2 [A12]). Back leaves the player. */
@Composable
private fun ResumeDialog(posMs: Long, onResume: () -> Unit, onStartOver: () -> Unit, onDismiss: () -> Unit) {
    val resume = remember { FocusRequester() }
    LaunchedEffect(Unit) { requestFocusSoon(resume) { TvPlayerState.resumeFocused } }
    val pill = RoundedCornerShape(50)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            FerryButton(
                onClick = onClickLogged("tv_player.resume", onResume),
                modifier = Modifier.tvFocusRing(pill) { TvPlayerState.resumeFocused = it }.focusRequester(resume).testTag("tv-resume"),
            ) { Text(stringResource(R.string.resume_from, ResumeRule.clock(posMs))) }
        },
        dismissButton = {
            FerryTonalButton(onClick = onClickLogged("tv_player.start_over", onStartOver), modifier = Modifier.tvFocusRing(pill).testTag("tv-start-over")) {
                Text(stringResource(R.string.start_over))
            }
        },
        modifier = Modifier.testTag("tv-resume-dialog"),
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
    /** Playback position when the player screen last closed (tests: what the resume store should hold). */
    @Volatile var closedAtMs: Long? = null
}
