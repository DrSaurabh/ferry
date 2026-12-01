package app.ferry.ui.tv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.player.CodecName
import app.ferry.player.PlayerRules
import app.ferry.player.RotationTransform
import android.graphics.Matrix
import android.view.TextureView
import androidx.media3.common.VideoSize
import androidx.media3.ui.PlayerView
import app.ferry.player.FerryLoadErrorPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The TV video player's engine (design §5.2 [T2], plan §4.10): ExoPlayer over the **shared** Wi-Fi-bound OkHttp
 * client (`OkHttpDataSource`, connect 8 s / read 20 s [CP2] [B13], `X-Ferry-Device` [CP15]), [FerryLoadErrorPolicy]
 * (8 retries 1 s apart: the reconnect after the PC's 60 s idle drop, proven in Ph0b, H37) and a 15 s / 50 s buffer.
 * It also turns an unplayable video or sound into the plain-English line of [message] [A12]. Main thread only.
 */
@OptIn(UnstableApi::class)
class PlayerHost(ctx: Context, val url: String, val title: String) {
    private val res = ctx.applicationContext.resources

    /** The line to show over the video ("This TV can't play this video format (HEVC)"), or null. */
    val message = MutableStateFlow<String?>(null)

    /** The video is advancing right now (keep-screen-on follows it, audit O4). */
    val playing = MutableStateFlow(false)

    /**
     * Audit O15: a line that came from the track list only (not from a playback error). The player may still play a
     * track it calls "not supported" (one that merely exceeds what the decoder advertises, e.g. 4K on a 1080p stick),
     * so the "format" line goes away as soon as a video frame is drawn, and the "sound" line after [SOUND_NOTE_MS].
     */
    private var trackLine: String? = null
    private var frameShown = false
    private var preparedAt = 0L
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Evidence for the tests and the log (T2: no `PlaybackException` across a long pause). */
    @Volatile var playbackError: PlaybackException? = null
        private set
    val loadErrors = AtomicInteger()
    /** Frames the renderer dropped (logged with `play event=stop dropped=`). */
    val dropped = AtomicInteger()
    /** The rotation tag of the video on show (first frame), for tests and the log. */
    @Volatile var firstFrameRotation: Int? = null
        private set
    @Volatile var videoSizeNow: VideoSize = VideoSize.UNKNOWN
        private set

    /** The PlayerView showing this player (set by the screen): its size for the log, its TextureView for M2. */
    var view: PlayerView? = null
    val loadsStarted = AtomicInteger()

    val player: ExoPlayer = run {
        val client = AppGraph.httpClient().newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        val sources = DefaultMediaSourceFactory(OkHttpDataSource.Factory(client)).setLoadErrorHandlingPolicy(FerryLoadErrorPolicy)
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 50_000, 2_500, 5_000).build()
        ExoPlayer.Builder(ctx).setMediaSourceFactory(sources).setLoadControl(load)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000) // the controller's icons match the D-pad's ±10 s
            .build()
    }

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                playbackError = error
                message.value = errorLine(error)
                AppGraph.log("player", "error ${error.errorCodeName}: ${error.message} (cause ${error.cause}) → ${message.value}")
                // A7 (CO6): which video and which format failed.
                AppGraph.event(
                    "play", "event" to "error", "pos" to player.currentPosition, "error" to error.errorCodeName,
                    "name" to title, "codec" to (player.videoFormat?.sampleMimeType ?: player.audioFormat?.sampleMimeType),
                )
                AppGraph.event("err.shown", "text" to message.value, "screen" to "tv_player")
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing.value = isPlaying
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) AppGraph.event("play", "event" to "end", "pos" to player.currentPosition)
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (playbackError != null) return // an error line stays
                val video = unsupported(tracks, C.TRACK_TYPE_VIDEO)
                val audio = unsupported(tracks, C.TRACK_TYPE_AUDIO)
                val line = when {
                    video != null && !frameShown -> res.getString(R.string.cant_play_format, video)
                    audio != null -> res.getString(R.string.cant_play_sound, audio)
                    else -> null
                } ?: return
                val fresh = trackLine != line
                trackLine = line
                message.value = line
                AppGraph.log("player", "tracks: $line")
                if (fresh) AppGraph.event("err.shown", "text" to line, "screen" to "tv_player") // A7 (CO6): an error the user saw
                if (video == null || frameShown) main.postDelayed({ clearTrackLine(line, "shown for ${SOUND_NOTE_MS / 1000} s") }, SOUND_NOTE_MS)
            }

            override fun onRenderedFirstFrame() {
                if (!frameShown) {
                    // M2: the rotation facts that judge B3 on the real stick (rotation tag, what Media3 left to the
                    // view, the view's size) next to the first-frame time.
                    val f = player.videoFormat
                    val size = f?.let { "${it.width}x${it.height}" }
                    @Suppress("DEPRECATION")
                    val unapplied = player.videoSize.unappliedRotationDegrees
                    val v = view
                    AppGraph.event(
                        "play", "event" to "first_frame", "first_frame_ms" to (System.currentTimeMillis() - preparedAt),
                        "codec" to f?.sampleMimeType, "size" to size, "rotation" to (f?.rotationDegrees ?: 0),
                        "unapplied" to unapplied, "view" to v?.let { "${it.width}x${it.height}" },
                    )
                    firstFrameRotation = f?.rotationDegrees ?: 0
                }
                frameShown = true
                trackLine?.let { clearTrackLine(it, "the video does play") }
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadStarted(t: AnalyticsListener.EventTime, l: LoadEventInfo, d: MediaLoadData) {
                loadsStarted.incrementAndGet()
            }

            override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                dropped.addAndGet(droppedFrames) // M2 / design §3: the cost of TextureView on the stick
            }

            override fun onVideoSizeChanged(t: AnalyticsListener.EventTime, videoSize: VideoSize) {
                videoSizeNow = videoSize
                if (RotationTransform.MANUAL_ROTATION) applyManualRotation()
            }

            override fun onLoadError(
                t: AnalyticsListener.EventTime, l: LoadEventInfo, d: MediaLoadData, e: IOException, cancelled: Boolean,
            ) {
                val n = loadErrors.incrementAndGet()
                AppGraph.log("player", "load error #$n (retrying): ${e.javaClass.simpleName}: ${e.message} (cause ${e.cause})")
            }
        })
    }

    /** Starts loading [url]; playback starts at [startMs] once [play] is called (or at once if [autoPlay]). */
    fun prepare(startMs: Long, autoPlay: Boolean) {
        player.setMediaItem(MediaItem.fromUri(url), startMs.coerceAtLeast(0))
        player.playWhenReady = autoPlay
        player.prepare()
        preparedAt = System.currentTimeMillis()
        AppGraph.log("player", "open $title at ${startMs / 1000} s")
        AppGraph.event("play", "event" to "start", "pos" to startMs, "name" to title) // A7 (CO6)
    }

    /** OK / Play-Pause. */
    fun toggle() {
        if (player.playWhenReady) player.pause() else player.play()
    }

    /** ±10 s (D-pad), ±30 s (Rewind / Fast-forward); stays inside the video. */
    fun seekBy(deltaMs: Long) {
        val dur = player.duration
        var to = player.currentPosition + deltaMs
        if (dur != C.TIME_UNSET && dur > 0) to = to.coerceAtMost(dur - 1_000)
        player.seekTo(to.coerceAtLeast(0))
    }

    /** M2 fallback, only with [RotationTransform.MANUAL_ROTATION]: the TextureView's matrix from the rotation tag. */
    private fun applyManualRotation() {
        val tv = view?.videoSurfaceView as? TextureView ?: return
        val f = player.videoFormat ?: return
        val r = RotationTransform.compute(tv.width.toFloat(), tv.height.toFloat(), f.width.toFloat(), f.height.toFloat(), f.rotationDegrees)
        tv.setTransform(Matrix().apply { setValues(r.values) })
        AppGraph.log("player", "manual rotation ${f.rotationDegrees}: box ${r.boxW.toInt()}x${r.boxH.toInt()}")
    }

    fun release() {
        main.removeCallbacksAndMessages(null)
        player.release()
    }

    /** Takes a track-list line off the screen if it is still the one showing (never an error line). */
    private fun clearTrackLine(line: String, why: String) {
        if (trackLine == line && message.value == line && playbackError == null) {
            message.value = null
            trackLine = null
            AppGraph.log("player", "message cleared: $why")
        }
    }

    /** A track type that is present but has no playable track: its codec name, else null. */
    private fun unsupported(tracks: Tracks, type: Int): String? {
        val groups = tracks.groups.filter { it.type == type }
        if (groups.isEmpty() || groups.any { it.isSupported }) return null
        return codec(groups.first().getTrackFormat(0))
    }

    private companion object {
        const val SOUND_NOTE_MS = 8_000L
    }

    private fun codec(f: Format?): String = CodecName.of(f?.sampleMimeType, f?.codecs)

    private fun errorLine(e: PlaybackException): String {
        val decoder = e.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        val container = e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
        val f = (e as? ExoPlaybackException)?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }?.rendererFormat
            ?: player.videoFormat
        // M24: a decoder error on a video bigger than the TV's decoders take says so (PlayerRules).
        return when (PlayerRules.line(decoder, container, f?.sampleMimeType, f?.width ?: 0, f?.height ?: 0, f?.rotationDegrees ?: 0, TvCaps.info())) {
            PlayerRules.Line.TOO_LARGE -> res.getString(R.string.tv_too_large)
            PlayerRules.Line.FORMAT -> res.getString(R.string.cant_play_format, codec(f))
            PlayerRules.Line.OTHER -> res.getString(R.string.cant_play)
        }
    }
}
