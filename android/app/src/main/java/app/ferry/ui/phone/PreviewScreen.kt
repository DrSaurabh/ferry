package app.ferry.ui.phone

import android.content.ContentUris
import android.provider.MediaStore
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.media.MediaItem
import app.ferry.media.MediaRepo
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.ZoomState
import app.ferry.ui.nav.Navigator
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the instrumented `PreviewTest` reads (in-process): the photo's current zoom and whether the video plays. */
object PreviewProbe {
    @Volatile var photoScale = 1f
    @Volatile var videoPlaying = false
}

/**
 * Preview before sending (design §5.6, P12, M24; Ph14): a video plays in a TextureView `PlayerView` (sound on, ±10 s,
 * play/pause; `res/layout/phone_preview_player.xml`), a photo is pinch-zoomable ([ZoomState]); the top line says
 * "4K · 0:42". Opened from the picker (▶ on a video, long-press on any cell); Back returns to the picker with the
 * picks as they were (the picker's ViewModel outlives this screen).
 */
@Composable
fun PreviewScreen(nav: Navigator, item: MediaItem) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    val uri = remember(item.id) { ContentUris.withAppendedId(MediaRepo.collection(item.isVideo), item.id) }
    var line by remember { mutableStateOf("") }
    var tooLarge by remember { mutableStateOf(false) }
    // U7 (Ph18 [PO12]): when the last TV's caps are known, a video it can't decode says so here.
    LaunchedEffect(item.id) {
        val caps = AppGraph.lastTvCaps
        if (item.isVideo && caps != null) {
            tooLarge = withContext(Dispatchers.IO) {
                app.ferry.media.VideoProbe.read(ctx, uri)?.let { v -> app.ferry.cast.CapsVerdict.tooLarge(v.width, v.height, v.rotation, v.mime, caps) } == true
            }
        }
    }
    LaunchedEffect(item.id) {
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
            AppGraph.log("preview", "open video=${item.isVideo} ${w}x$h ${item.durationMs} ms")
            PreviewLine.of(w, h, item.durationMs, item.isVideo)
        }
    }
    Column(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing).testTag("preview")) {
        Box(Modifier.background(MaterialTheme.colorScheme.background).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Column {
                PhoneTopBar(item.name, showBack = nav.stack.size > 1)
                if (line.isNotEmpty()) Text(line, Modifier.testTag("preview-line"), style = MaterialTheme.typography.bodyMedium)
                if (tooLarge) Text(androidx.compose.ui.res.stringResource(app.ferry.R.string.cast_too_large), Modifier.testTag("preview-too-large"),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (item.isVideo) PreviewVideo(uri) else PreviewPhoto(uri)
        }
    }
}

@Composable
private fun PreviewVideo(uri: android.net.Uri) {
    val ctx = LocalContext.current
    val player = remember {
        ExoPlayer.Builder(ctx).setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            // A7 (CO21): a call or another app's sound pauses the preview (audio focus).
            .setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
            .build().apply {
            setMediaItem(ExoItem.fromUri(uri))
            prepare()
            playWhenReady = true
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    PreviewProbe.videoPlaying = isPlaying
                }
            })
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            PreviewProbe.videoPlaying = false
            player.release()
        }
    }
    // A7 (CO21, V8): Home, another app or the screen lock pauses the preview (no sound from "nowhere").
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { player.pause() }
    AndroidView(
        factory = { c ->
            (LayoutInflater.from(c).inflate(R.layout.phone_preview_player, null, false) as PlayerView).apply {
                this.player = player
                setShowNextButton(false)
                setShowPreviousButton(false)
            }
        },
        onRelease = { it.player = null },
        modifier = Modifier.fillMaxSize().testTag("preview-video"),
    )
}

@Composable
private fun PreviewPhoto(uri: android.net.Uri) {
    val zoom = remember { ZoomState() }
    var contentW by remember { mutableStateOf(0f) }
    var contentH by remember { mutableStateOf(0f) }
    var viewW by remember { mutableStateOf(0f) }
    var viewH by remember { mutableStateOf(0f) }
    Box(
        // B150: the zoomed image must not draw over the top bar (Back, ⋮, name), seen in run 46278285747.
        Modifier.fillMaxSize().clipToBounds()
            .onSizeChanged {
                viewW = it.width.toFloat()
                viewH = it.height.toFloat()
                zoom.setSizes(viewW, viewH, contentW, contentH)
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, factor, _ ->
                    zoom.zoomBy(factor)
                    zoom.panBy(pan.x, pan.y)
                    PreviewProbe.photoScale = zoom.scale
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (zoom.scale > 1.01f) zoom.fit() else zoom.zoomTo(2f)
                    PreviewProbe.photoScale = zoom.scale
                })
            }
            .testTag("preview-photo"),
    ) {
        AsyncImage(
            model = uri,
            contentDescription = null,
            contentScale = ContentScale.Fit,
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
    DisposableEffect(Unit) {
        PreviewProbe.photoScale = 1f
        onDispose { }
    }
}
