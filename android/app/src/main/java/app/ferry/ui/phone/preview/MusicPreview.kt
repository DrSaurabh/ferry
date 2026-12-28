package app.ferry.ui.phone.preview

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.fs.FsEntry
import app.ferry.core.reader.DocRef
import app.ferry.player.ResumeRule
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryIconButton
import app.ferry.ui.common.Format
import app.ferry.ui.common.LogError
import app.ferry.ui.common.TapLog
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.phone.pc.LookViewModel
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.looked
import app.ferry.ui.reader.phone.ReaderTopBar
import app.ferry.ui.reader.phone.saveText
import app.ferry.ui.theme.FerryTokens
import kotlinx.coroutines.delay

/** Where the phone's two players read from: files of this phone, and other devices through Ferry's own client: home addresses, no redirects (CO306). */
@OptIn(UnstableApi::class)
internal fun homeSources(ctx: android.content.Context) = DefaultDataSource.Factory(ctx, androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(AppGraph.httpClient()))

/** Test evidence: the music on the phone's screen. */
object MusicProbe {
    @Volatile var name: String? = null
    @Volatile var player: ExoPlayer? = null
    @Volatile var playing = false
    @Volatile var positionMs = 0L
    @Volatile var lengthMs = 0L
    @Volatile var message: Int? = null
}

/** What went wrong, in his words; which of them another try may help. */
object MusicWords {
    fun of(code: Int): Int = when (code) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> R.string.doc_moved
        in 2000..2999 -> R.string.doc_no_device // everything else about fetching it
        else -> R.string.music_cant_play
    }
    val again = setOf(R.string.doc_no_device, R.string.doc_moved)
}

/**
 * 2.3 Ph59 (D3, design §9): music and sound of another device, or one that arrived here: an icon, the name, a bar, play and
 * ± 10 s, played from where it is. It stops when this screen is left and pauses for a call, for another app's sound, when
 * headphones are pulled out and when Ferry leaves the screen: nothing of Ferry plays on unseen (rule 8).
 */
@OptIn(UnstableApi::class)
@Composable
fun MusicPreview(nav: Navigator, doc: DocRef) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    val conn by AppGraph.connection.state.collectAsState()
    val look: LookViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val now = looked(look, conn, if (doc.pc) null else doc.device)
    val device = doc.device
    val loc = doc.loc
    val api = now.api.takeIf { device != null && now.key?.let { k -> device.fits(k.id, k.name) } == true } // rule 0: its own device only
    var message by remember { mutableStateOf<Int?>(null) }
    var playing by remember { mutableStateOf(false) }
    var at by remember { mutableLongStateOf(0L) }
    var length by remember { mutableLongStateOf(0L) }
    var turn by remember { mutableIntStateOf(0) } // "Try again"
    val player = remember {
        // Progressive only: a list of addresses (m3u8) under a music name is refused, not followed.
        ExoPlayer.Builder(ctx, ProgressiveMediaSource.Factory(homeSources(ctx)))
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build().apply { trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build() }
    }

    fun failed(text: Int, reason: String) {
        if (message != null) return
        AppGraph.event("preview", "event" to "failed", "kind" to "music", "reason" to reason)
        message = text
        player.stop()
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                MusicProbe.playing = isPlaying
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (!tracks.isEmpty && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) failed(R.string.music_cant_play, "no_audio")
            }

            override fun onPlayerError(error: PlaybackException) = failed(MusicWords.of(error.errorCode), error.errorCodeName)
        }
        player.addListener(listener)
        AppGraph.event("preview", "event" to "open", "kind" to "music")
        MusicProbe.player = player
        MusicProbe.name = doc.name
        onDispose {
            player.removeListener(listener)
            player.release()
            AppGraph.event("preview", "event" to "close", "kind" to "music")
            MusicProbe.player = null
            MusicProbe.name = null
            MusicProbe.playing = false
            MusicProbe.message = null
        }
    }
    LaunchedEffect(turn) {
        message = null
        val from = doc.uri ?: if (api != null && loc != null) api.absoluteUrl(api.fsFileUrl(loc)) else null
        if (from == null) return@LaunchedEffect failed(R.string.doc_no_device, "gone")
        player.setMediaItem(MediaItem.fromUri(Uri.parse(from)))
        player.prepare()
        player.play()
    }
    LaunchedEffect(player) {
        while (true) {
            at = player.currentPosition
            length = player.duration.takeIf { it != C.TIME_UNSET } ?: 0
            MusicProbe.positionMs = at
            MusicProbe.lengthMs = length
            delay(200)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    val view = LocalView.current
    DisposableEffect(view, playing) { // the screen off would be leaving it: the music would stop after half a minute
        view.keepScreenOn = playing
        onDispose { view.keepScreenOn = false }
    }
    SideEffect { MusicProbe.message = message }

    fun toggle() {
        if (player.isPlaying) return player.pause()
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }

    Box(Modifier.fillMaxSize().background(FerryTokens.background).testTag("music")) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 88.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(144.dp).background(MaterialTheme.colorScheme.primaryContainer, FerryTokens.shapeL), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_music_note), contentDescription = null, modifier = Modifier.size(80.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Text(doc.name, Modifier.testTag("music-name"), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
            val m = message
            if (m != null) {
                val words = stringResource(m, device?.name.orEmpty().ifBlank { stringResource(R.string.your_pc) }, Format.size(doc.size))
                LogError(words)
                Text(words, Modifier.testTag("music-message"), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
                if (m in MusicWords.again) FerryButton(onClick = onClickLogged("music.again") { turn++ }) { Text(stringResource(R.string.try_again)) }
            } else {
                var drag by remember { mutableStateOf(false) }
                var to by remember { mutableFloatStateOf(0f) }
                val where = if (drag) to.toLong() else at.coerceIn(0, maxOf(length, 0))
                val says = stringResource(R.string.music_place, ResumeRule.clock(where), ResumeRule.clock(length))
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                    Slider(
                        where.toFloat(), { drag = true; to = it }, enabled = length > 0, valueRange = 0f..maxOf(length, 1L).toFloat(),
                        onValueChangeFinished = { TapLog.tap("music.seek"); player.seekTo(to.toLong()); at = to.toLong(); drag = false },
                        modifier = Modifier.testTag("music-slider").semantics { contentDescription = says },
                        colors = SliderDefaults.colors(inactiveTrackColor = FerryTokens.surfaceContainerHigh),
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(ResumeRule.clock(where), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (length > 0) Text(ResumeRule.clock(length), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    FerryIconButton(onClickLogged("music.back10") { player.seekBack() }, R.drawable.ic_replay_10, stringResource(R.string.remote_back10), size = 56.dp)
                    FerryIconButton(onClickLogged("music.play") { toggle() }, if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow,
                        stringResource(if (playing) R.string.remote_pause else R.string.remote_play), Modifier.testTag("music-play"), size = 80.dp, filled = true)
                    FerryIconButton(onClickLogged("music.fwd10") { player.seekForward() }, R.drawable.ic_forward_10, stringResource(R.string.remote_fwd10), size = 56.dp)
                }
            }
        }
        ReaderTopBar(
            title = "", onBack = { nav.pop() }, onTv = null,
            onSave = if (api != null && device != null && loc != null) ({
                PcExplorer.save(ctx, api, device, listOf(loc to FsEntry(doc.name, doc.kind, doc.size, doc.mtimeMs)), !doc.pc)
            }) else null,
            status = saveText(doc), modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}
