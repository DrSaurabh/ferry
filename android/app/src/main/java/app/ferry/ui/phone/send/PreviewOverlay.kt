package app.ferry.ui.phone.send

import android.content.ContentUris
import android.provider.MediaStore
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.media.MediaItem
import app.ferry.media.MediaRepo
import app.ferry.media.MediaThumb
import app.ferry.player.PhoneResume
import app.ferry.player.ResumeRule
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.FerryIconButton
import app.ferry.ui.common.Format
import app.ferry.ui.common.ZoomState
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.phone.PreviewLine
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** CO315: why a video isn't shown, in his words. */
object PreviewWords {
    fun of(code: Int): Int = when (code) {
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> R.string.look_cant_open
        in 2000..2999 -> R.string.preview_no_answer // everything else about fetching it
        else -> R.string.preview_cant_show
    }
}

/** What instrumented tests read in-process: the overlay, its page, the photo's zoom and whether the video plays. */
object PreviewProbe {
    @Volatile var open = false
    @Volatile var page = -1
    @Volatile var photoScale = 1f
    @Volatile var videoPlaying = false
    /** 2.3 RF2: the overlay's player, the place "Continued from …" names while it shows, and the view's keep-screen-on. */
    @Volatile var player: ExoPlayer? = null
    @Volatile var continuedMs: Long? = null
    @Volatile var keepsScreenOn = false
}

/**
 * 2.3 RF2 (A2): the saved place of the video the overlay's player **holds** ([key], null = none or not from another
 * device). The shown page changes before the player does, so a save never asks the page for its key. Main thread.
 */
private class PreviewPlace(private val player: ExoPlayer) {
    private var key: String? = null

    /** The picture (or sound) of the loaded video has started: from now on its position counts. */
    var reached = false

    fun save(why: String) {
        val k = key ?: return
        val pos = player.currentPosition
        val dur = player.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET } ?: -1
        val state = player.playbackState
        when (PhoneResume.onStop(reached, state == Player.STATE_IDLE, state == Player.STATE_ENDED, pos, dur)) {
            PhoneResume.Stop.SAVE -> {
                AppGraph.resume.save(k, pos, dur)
                AppGraph.detailed("play", "event" to "resume_saved", "why" to why, "pos" to pos)
            }
            PhoneResume.Stop.CLEAR -> forget(k, why)
            PhoneResume.Stop.NOTHING -> {}
        }
    }

    /** Saves the video being left; until [loaded] nothing the player reports is saved. */
    fun leave(why: String) {
        save(why)
        key = null
        reached = false
    }

    fun loaded(k: String?) {
        key = k
    }

    fun startOver() {
        key?.let { forget(it, "start_over") }
        player.seekTo(0)
        player.play()
    }

    private fun forget(k: String, why: String) {
        if (AppGraph.resume.get(k) == null) return
        AppGraph.resume.remove(k)
        AppGraph.detailed("play", "event" to "resume_cleared", "why" to why)
    }
}

/**
 * The preview overlay (design §3.3, P21, B15, M236c; mockup `phone-preview`): a full-screen layer **over** the live
 * grid (which stays composed and keeps its scroll; the bottom bar is hidden by the caller), a pager across the shown
 * grid's items in grid order starting at the tapped one. Photo: pinch / double-tap zoom ([ZoomState]); video: one
 * ExoPlayer for the whole overlay (TextureView `PlayerView`, 2.1 P12), moved to the page that is shown and released
 * when the overlay closes. Top: ← · name + info line · the round select tick (toggles the pick without leaving).
 * Bottom: [actionLabel] (Send N / Play on TV). Back / ← closes ([onClose] with the last page).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PreviewOverlay(
    items: List<MediaItem>,
    startIndex: Int,
    sel: Set<Long>,
    dayLabel: (Long) -> String,
    onToggle: (MediaItem) -> Unit,
    actionLabel: (picks: Int) -> String,
    actionTap: String,
    onAction: (MediaItem) -> Unit,
    onClose: (index: Int) -> Unit,
    /**
     * 2.2 Ph27a (design §4.1, M236b): items from the PC explorer — the absolute `fs/file` URL of an item (photo
     * and video load from the PC; no MediaStore size query, no select tick). null = MediaStore items (Send tab).
     */
    remote: ((MediaItem) -> String)? = null,
    /**
     * 2.3 RF2 (A2, H220): the key of an item's saved place ([app.ferry.player.ResumeRule.key], from the other device's own
     * listing): its video continues where it stopped. null = always from the start (Send tab).
     */
    resumeKey: ((MediaItem) -> String?)? = null,
    /** Ph35 (X2, design §3.3, M236b): the second button "Play on TV" / "Show on TV" ([tvTap] = its tap id); null = none. */
    onTv: ((MediaItem) -> Unit)? = null,
    tvLabel: (MediaItem) -> String = { "" },
    tvTap: String = "",
    /** A line above the buttons (Ph35: why the picks can't be played together). */
    note: String? = null,
) {
    val ctx = LocalContext.current
    val pager = rememberPagerState(initialPage = startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))) { items.size }
    val page = pager.settledPage.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val item = items.getOrNull(page)
    BackHandler { onClose(page) }
    var zoomed by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    // 2.3 RF2: the video was loaded at this saved place; the line about it shows from the first picture on.
    var continuedMs by remember { mutableStateOf<Long?>(null) }
    var pictureShown by remember { mutableStateOf(false) }
    var cantShow by remember { mutableStateOf<Int?>(null) } // CO315: why the page on show stays black
    val player = remember {
        ExoPlayer.Builder(ctx, androidx.media3.exoplayer.source.DefaultMediaSourceFactory(app.ferry.ui.phone.preview.homeSources(ctx))).setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            // A7 (CO21): a call or another app's sound pauses the preview (audio focus).
            .setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
            .build()
    }
    val place = remember { PreviewPlace(player) }
    DisposableEffect(player) {
        fun reached() {
            if (place.reached) return
            place.reached = true
            pictureShown = true
            continuedMs?.let { AppGraph.event("play", "event" to "resumed", "pos" to it) }
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                PreviewProbe.videoPlaying = isPlaying
                playing = isPlaying
                if (isPlaying) reached() else place.save("pause")
            }

            override fun onRenderedFirstFrame() = reached()

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                continuedMs = null // no picture, so nothing was continued (rule 5)
                AppGraph.event("preview", "event" to "failed", "kind" to "video", "reason" to error.errorCodeName)
                cantShow = PreviewWords.of(error.errorCode)
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    DisposableEffect(Unit) {
        // B315: the page is published with `open` (the LaunchedEffect below runs a frame later; a test that saw
        // `open` could read page -1, PcExplorerTest run 49676490352).
        PreviewProbe.page = page
        PreviewProbe.open = true
        PreviewProbe.player = player
        AppGraph.log("preview", "overlay shown")
        onDispose {
            AppGraph.log("preview", "overlay disposed")
            PreviewProbe.open = false
            PreviewProbe.page = -1
            PreviewProbe.videoPlaying = false
            PreviewProbe.player = null
            PreviewProbe.continuedMs = null
            PreviewProbe.keepsScreenOn = false
            place.leave("close") // every way out of the overlay comes here, also without a Back
            player.release()
        }
    }
    // A7 (CO21, V8): Home, another app or the screen lock pauses the preview (no sound from "nowhere").
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        player.pause()
        place.save("stop")
    }
    LaunchedEffect(player) { // Android may end Ferry without a word: at most 10 s are lost
        while (true) {
            delay(ResumeRule.TICK_MS)
            if (player.isPlaying) place.save("tick")
        }
    }
    LaunchedEffect(continuedMs, pictureShown) {
        if (continuedMs == null || !pictureShown) return@LaunchedEffect
        delay(PhoneResume.LINE_MS)
        continuedMs = null
    }
    // The one player follows the shown page: a video plays, anything else stops it.
    LaunchedEffect(item?.id) {
        PreviewProbe.page = page
        zoomed = false
        PreviewProbe.photoScale = 1f
        // RF2: the place of the video being left is read before the player gets anything new.
        place.leave("next")
        continuedMs = null
        pictureShown = false
        cantShow = null
        if (item != null && item.isVideo) {
            val key = resumeKey?.invoke(item)
            val startMs = PhoneResume.startMs(key?.let { AppGraph.resume.get(it) })
            continuedMs = startMs.takeIf { it > 0 }
            player.setMediaItem(ExoItem.fromUri(remote?.let { android.net.Uri.parse(it(item)) } ?: uriOf(item)), startMs)
            place.loaded(key)
            player.prepare()
            player.playWhenReady = true
        } else {
            player.stop()
            player.clearMediaItems()
        }
    }
    var line by remember { mutableStateOf("") }
    var tooLarge by remember { mutableStateOf(false) }
    LaunchedEffect(item?.id) {
        line = ""
        tooLarge = false
        val m = item ?: return@LaunchedEffect
        if (remote != null) { // a PC file: what the listing says (size, date); its pixels are not asked for
            val taken = dayLabel(m.dateModifiedS) + " " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(m.dateModifiedS * 1000))
            line = PreviewLine.of(0, 0, 0, false, Format.size(m.size), taken)
            return@LaunchedEffect
        }
        val uri = uriOf(m)
        line = withContext(Dispatchers.IO) {
            var w = 0
            var h = 0
            try {
                ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT), null, null, null)?.use {
                    if (it.moveToFirst()) {
                        w = it.getInt(0)
                        h = it.getInt(1)
                    }
                }
            } catch (e: Exception) {
                AppGraph.log("preview", "size query failed: $e")
            }
            val taken = dayLabel(m.dateModifiedS) + " " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(m.dateModifiedS * 1000))
            PreviewLine.of(w, h, m.durationMs, m.isVideo, Format.size(m.size), taken)
        }
        // U7 (Ph18 [PO12]): when the last TV's caps are known, a video it can't decode says so here.
        val caps = AppGraph.lastTvCaps
        if (m.isVideo && caps != null) {
            tooLarge = withContext(Dispatchers.IO) {
                app.ferry.media.VideoProbe.read(ctx, uri)?.let { v -> app.ferry.cast.CapsVerdict.tooLarge(v.width, v.height, v.rotation, v.mime, caps) } == true
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).testTag("preview")) {
        HorizontalPager(
            state = pager,
            key = { items[it].id },
            userScrollEnabled = !zoomed,
            beyondViewportPageCount = 0,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 72.dp, bottom = 88.dp),
        ) { p ->
            val m = items[p]
            if (m.isVideo && p == page && cantShow != null) {
                Box(Modifier.fillMaxSize()) // the words stand here, without the player's buttons across them
            } else if (m.isVideo && p == page) {
                AndroidView(
                    factory = { c ->
                        (LayoutInflater.from(c).inflate(R.layout.phone_preview_player, null, false) as PlayerView).apply {
                            setShowNextButton(false)
                            setShowPreviousButton(false)
                        }
                    },
                    update = {
                        it.player = player
                        it.keepScreenOn = playing // RF2: the screen stays on while the video plays, not while it is paused
                        PreviewProbe.keepsScreenOn = it.keepScreenOn
                    },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize().testTag("preview-video"),
                )
            } else if (m.isVideo && remote != null) {
                Box(Modifier.fillMaxSize()) // the PC's video shows when its page is the one shown
            } else if (m.isVideo) {
                AsyncImage(model = MediaThumb(m.id, true), contentDescription = null, imageLoader = AppGraph.thumbnails,
                    contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else {
                PreviewPhoto(m, remote?.invoke(m), onFailed = { if (p == page) cantShow = R.string.preview_cant_show_photo }, onZoomed = { if (p == page) zoomed = it })
            }
        }
        cantShow?.let { why ->
            val words = stringResource(why)
            app.ferry.ui.common.LogError(words)
            Text(words, Modifier.align(Alignment.Center).padding(32.dp).testTag("preview-cant-show"), style = MaterialTheme.typography.titleMedium, color = Color.White,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        // Top: ← · name + info line · select tick; under it (RF2) "Continued from 12:34 · Start over".
        Column(Modifier.fillMaxWidth()) {
            Row(
                // Top and sides only: the bottom inset left a gap between the title bar and the line under it.
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.6f))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FerryIconButton(onClickLogged("preview.back") { onClose(page) }, R.drawable.ic_arrow_back, stringResource(R.string.back),
                    modifier = Modifier.testTag("preview-back"))
                Column(Modifier.weight(1f)) {
                    Text(item?.name.orEmpty(), style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("preview-name"))
                    if (line.isNotEmpty()) Text(line, Modifier.testTag("preview-line"), style = MaterialTheme.typography.bodySmall, color = Color.White)
                    if (tooLarge) Text(stringResource(R.string.cast_too_large), Modifier.testTag("preview-too-large"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (item != null && remote == null) {
                    val picked = item.id in sel
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        FerryIconButton(
                            onClickLogged("preview.select") { onToggle(item) },
                            if (picked) R.drawable.ic_check_circle else R.drawable.ic_radio_button_unchecked,
                            stringResource(if (picked) R.string.preview_selected else R.string.preview_select),
                            filled = picked,
                            modifier = Modifier.testTag("preview-tick"),
                        )
                        if (picked) Text(stringResource(R.string.preview_selected), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            val from = continuedMs?.takeIf { pictureShown }
            androidx.compose.runtime.SideEffect { PreviewProbe.continuedMs = from }
            if (from != null) Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 16.dp, vertical = 4.dp).testTag("preview-continued"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.preview_continued, ResumeRule.clock(from)), Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, color = Color.White)
                FerryTonalButton(onClickLogged("preview.start_over") {
                    place.startOver()
                    continuedMs = null
                }, Modifier.testTag("preview-start-over")) { Text(stringResource(R.string.start_over)) }
            }
        }
        // Bottom: the action (Send N / Play on TV).
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
            if (note != null) Text(note, Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.6f)).padding(bottom = 8.dp).testTag("preview-note"),
                style = MaterialTheme.typography.bodyMedium, color = Color.White)
            // 2.3 Ph47: no [actionTap] = nothing to do here but look (Received)
            if (item != null && actionTap.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FerryButton(onClickLogged(actionTap) { onAction(item) }, Modifier.weight(1f).heightIn(min = 56.dp).testTag("preview-action")) {
                    Text(actionLabel(sel.size), style = MaterialTheme.typography.titleMedium)
                }
                if (onTv != null) FerryTonalButton(onClickLogged(tvTap) { onTv(item) }, Modifier.weight(1f).heightIn(min = 56.dp).testTag("preview-tv")) {
                    Text(tvLabel(item), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

private fun uriOf(m: MediaItem) = ContentUris.withAppendedId(MediaRepo.collection(m.isVideo), m.id)

/**
 * One photo page: pinch zoom and pan ([ZoomState]), double-tap 2× / fit. A one-finger move at 1× is left to the
 * pager (only zooming or a zoomed photo consumes the gesture). B150: the image never draws outside its page.
 */
@Composable
private fun PreviewPhoto(m: MediaItem, url: String?, onFailed: () -> Unit, onZoomed: (Boolean) -> Unit) {
    val zoom = remember { ZoomState() }
    var contentW by remember { mutableFloatStateOf(0f) }
    var contentH by remember { mutableFloatStateOf(0f) }
    var viewW by remember { mutableFloatStateOf(0f) }
    var viewH by remember { mutableFloatStateOf(0f) }
    var lastTapMs by remember { mutableStateOf(0L) }
    val zoomedNow by androidx.compose.runtime.rememberUpdatedState(onZoomed)
    val failedNow by androidx.compose.runtime.rememberUpdatedState(onFailed)
    fun report() {
        PreviewProbe.photoScale = zoom.scale
        zoomedNow(zoom.scale > 1.01f)
    }
    Box(
        Modifier.fillMaxSize().clipToBounds()
            .onSizeChanged {
                viewW = it.width.toFloat()
                viewH = it.height.toFloat()
                zoom.setSizes(viewW, viewH, contentW, contentH)
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var moved = false
                    var multi = false
                    do {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.count { it.pressed }
                        if (pressed > 1) multi = true
                        if (pressed > 1 || zoom.scale > 1.01f) {
                            zoom.zoomBy(ev.calculateZoom())
                            val pan = ev.calculatePan()
                            zoom.panBy(pan.x, pan.y)
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            report()
                        }
                        if (ev.changes.any { (it.position - down.position).getDistance() > viewConfiguration.touchSlop }) moved = true
                    } while (ev.changes.any { it.pressed })
                    if (!moved && !multi) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapMs < viewConfiguration.doubleTapTimeoutMillis) {
                            if (zoom.scale > 1.01f) zoom.fit() else zoom.zoomTo(2f)
                            report()
                            lastTapMs = 0L
                        } else {
                            lastTapMs = now
                        }
                    }
                }
            }
            .testTag("preview-photo"),
    ) {
        AsyncImage(
            model = url ?: uriOf(m),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            onError = {
                AppGraph.event("preview", "event" to "failed", "kind" to "photo", "reason" to it.result.throwable.javaClass.simpleName)
                failedNow()
            },
            onSuccess = { s ->
                contentW = s.result.drawable.intrinsicWidth.toFloat()
                contentH = s.result.drawable.intrinsicHeight.toFloat()
                zoom.setSizes(viewW, viewH, contentW, contentH)
            },
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offsetX
                translationY = zoom.offsetY
            },
        )
    }
}
