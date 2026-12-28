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
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.SeekParameters
import app.ferry.core.cast.ControlV3
import app.ferry.core.cast.FrameStep
import app.ferry.core.cast.LoopMarks
import app.ferry.core.cast.LoopRules
import app.ferry.core.cast.SpeedRules
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ControlResult
import app.ferry.core.model.LoopInfo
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
        val sources = DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(ctx, OkHttpDataSource.Factory(client))).setLoadErrorHandlingPolicy(FerryLoadErrorPolicy)
        // M219(2): 5 s of back buffer from the key frame, so a frame step back (R22) needs no new download.
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 50_000, 2_500, 5_000)
            .setBackBuffer(5_000, true).build()
        ExoPlayer.Builder(ctx).setMediaSourceFactory(sources).setLoadControl(load)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000) // the controller's icons match the D-pad's ±10 s
            .build()
    }

    // ---- Ph29a: control v3 on the TV (design §5.2.4, M210, M219, R22–R24). Main thread unless noted.
    /** M210: rendered frames' PTS (fed on the playback thread by the metadata listener; guarded by itself). */
    val frames = FrameStep { formatFps.takeIf { it > 0f } }
    /** The rendered format's frame rate (any thread; from the metadata listener, never from the player). */
    @Volatile private var formatFps = -1f
    /** R24: the A–B loop. */
    val loop = LoopRules()
    private var loopMessage: PlayerMessage? = null
    /** R22: frame mode (Menu › Frame by frame, M228): ←/→ step one frame. */
    val frameMode = MutableStateFlow(false)
    /** R22: a step has been pending > 400 ms (the "…" badge). */
    val stepSlow = MutableStateFlow(false)
    /** R23: the speed now (1.0 = normal); the badge shows [speedBadge] for 2 s after a change. */
    val speed = MutableStateFlow(1.0)
    val speedBadge = MutableStateFlow(0)
    /** R24: the loop marks on show (null = none), for the bar marks and the state. */
    val loopMarks = MutableStateFlow<LoopInfo?>(null)
    /** The marks set so far (A and/or B), for the Menu labels. */
    val loopSet = MutableStateFlow<Pair<Long?, Long?>>(null to null)
    private var stepStartedAt = 0L
    private var stepDir = 0
    private var stepQueued = 0
    private var stepsDropped = 0
    /** Tests: PTS (µs) of the frame shown after each finished step, in order. */
    val stepPts = java.util.concurrent.CopyOnWriteArrayList<Long>()
    /** State v3 snapshots for the server threads ([TvStates]). */
    @Volatile var frameMsNow: Long? = null
        private set
    val speedNow: Double get() = speed.value
    val loopNow: LoopInfo? get() = loopMarks.value
    /** Any thread: the PTS (µs) of the last frame drawn (tests: the frame step's primary evidence, PO221). */
    fun lastFramePtsUs(): Long? = synchronized(frames) { frames.lastPtsUs() }
    /** Any thread: the frame interval measured so far (ms). */
    fun frameMsGuess(): Long = synchronized(frames) { frames.frameMs() }

    init {
        player.setVideoFrameMetadataListener { presentationTimeUs, _, format, _ ->
            formatFps = format.frameRate
            synchronized(frames) { frames.onFrame(presentationTimeUs) } // playback thread; nothing allocated
        }
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                // R206: ±10 s, the seek bar, scrubbing (not a frame step's own seek): no gap between frames to learn from.
                if (reason == Player.DISCONTINUITY_REASON_SEEK && stepStartedAt == 0L) synchronized(frames) { frames.jumped() }
            }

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
                if (stepStartedAt > 0) main.post { stepDone() } // after the listener saw the frame's PTS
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
        AppGraph.log("player", "open ${TvLook.logName(title, url) ?: "a video"} at ${startMs / 1000} s")
        AppGraph.event("play", "event" to "start", "pos" to startMs, "name" to TvLook.logName(title, url)) // A7 (CO6)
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
        userSeekTo(to.coerceAtLeast(0))
    }

    /** A seek the user asked for (remote ±10/30 s, phone seek / seek_to / scrub end): outside [A, B] clears the loop. */
    fun userSeekTo(toMs: Long) {
        player.setSeekParameters(SeekParameters.EXACT)
        player.seekTo(toMs.coerceAtLeast(0))
        if (loop.onUserSeek(toMs)) loopChanged("seek_outside")
    }

    /**
     * The v3 playback actions (design §5.3): scrub, frame, speed, loop. Main thread; the answer is the `ignored`
     * reason, or null = applied.
     */
    fun v3(c: ControlRequest): String? = when (c.action) {
        ControlV3.SCRUB -> {
            val to = c.positionMs ?: 0L
            if (c.phase == ControlV3.PHASE_END) {
                player.setSeekParameters(SeekParameters.EXACT)
                userSeekTo(to)
            } else {
                player.setSeekParameters(SeekParameters.CLOSEST_SYNC) // B16: fast while the finger moves
                player.seekTo(to.coerceAtLeast(0))
            }
            null
        }
        ControlV3.FRAME -> { frame(c.dir ?: 1, "phone"); null }
        ControlV3.SPEED -> setSpeed(c.value ?: 1.0, "phone")
        ControlV3.LOOP -> {
            val r = if (c.op != null) loop.op(c.op!!, player.currentPosition) else loop.marks(c.aMs!!, c.bMs!!)
            AppGraph.event("loop", "op" to (c.op ?: "marks"), "a_ms" to loop.a, "b_ms" to loop.b, "result" to (r ?: "applied"))
            if (r == null) loopChanged(c.op ?: "marks")
            r
        }
        else -> ControlResult.NO_PLAYER
    }

    /** R23: speed [value] (pitch kept); read back (M219(4)): not applied → `passthrough`, speed back to 1×. */
    fun setSpeed(value: Double, src: String): String? {
        player.setPlaybackSpeed(value.toFloat())
        val applied = player.playbackParameters.speed.toDouble()
        val r = SpeedRules.result(value, applied)
        if (r != null) player.setPlaybackSpeed(1f)
        speed.value = if (r == null) value else 1.0
        speedBadge.value++
        AppGraph.event("speed", "value" to value, "result" to (r ?: "applied"), "src" to src)
        return r
    }

    /** Menu › Loop (remote): set start / set end / clear at the current position. */
    fun loopOp(op: String): String? {
        val r = loop.op(op, player.currentPosition)
        AppGraph.event("loop", "op" to op, "a_ms" to loop.a, "b_ms" to loop.b, "result" to (r ?: "applied"), "src" to "remote")
        if (r == null) loopChanged(op)
        return r
    }

    /** The marks changed: the `PlayerMessage` at B (main looper, kept after delivery) jumps back to A. */
    private fun loopChanged(why: String) {
        loopMessage?.cancel()
        loopMessage = null
        val active = loop.active
        loopMarks.value = active?.let { LoopInfo(it.first, it.second) }
        loopSet.value = loop.a to loop.b
        if (active == null) {
            if (why != "set_a" && why != "set_b" && loop.jumps > 0) AppGraph.event("loop", "op" to "ended", "jumps" to loop.jumps, "why" to why)
        } else {
            loopMessage = player.createMessage { _, _ -> loop.onReachedB()?.let { player.seekTo(it) } }
                .setLooper(android.os.Looper.getMainLooper()).setPosition(active.second).setDeleteAfterDelivery(false).send()
        }
        view?.let { v -> // R24 [PS220b]: the marks on the TV's seek bar
            val marks = LoopMarks.times(loop.a, loop.b)
            v.setExtraAdGroupMarkers(marks, BooleanArray(marks.size))
        }
    }

    /**
     * R22, M210: one frame in [dir] (pauses first); EXACT seek to the middle of the neighbouring frame. While a step
     * is pending one more is queued (holding keeps stepping), further ones are dropped.
     */
    fun frame(dir: Int, src: String) {
        if (stepStartedAt > 0) {
            if (stepQueued == 0) stepQueued = dir else stepsDropped++
            return
        }
        player.pause()
        val posUs = player.currentPosition * 1_000
        val target = synchronized(frames) {
            val pts = frames.lastPtsUs()
            // the PTS is media time; if it is not near the position (an offset), step from the position instead
            if (pts != null && kotlin.math.abs(pts - posUs) <= 1_000_000) frames.targetUs(dir, pts)
            else posUs + frames.intervalUs() * dir
        }
        frameMsNow = synchronized(frames) { frames.frameMs() }
        stepStartedAt = android.os.SystemClock.elapsedRealtime()
        stepDir = dir
        player.setSeekParameters(SeekParameters.EXACT)
        player.seekTo((target / 1_000).coerceAtLeast(0))
        main.postDelayed(slowCheck, SLOW_STEP_MS)
        main.postDelayed(stepTimeout, STEP_TIMEOUT_MS)
        AppGraph.log("player", "frame $dir ($src) → ${target / 1_000} ms")
    }

    private val slowCheck = Runnable { if (stepStartedAt > 0) stepSlow.value = true }
    private val stepTimeout = Runnable { if (stepStartedAt > 0) stepDone() } // no new frame drawn (end, error)

    private fun stepDone() {
        if (stepStartedAt == 0L) return
        val ms = android.os.SystemClock.elapsedRealtime() - stepStartedAt
        stepStartedAt = 0
        main.removeCallbacks(slowCheck)
        main.removeCallbacks(stepTimeout)
        stepSlow.value = false
        synchronized(frames) { frames.lastPtsUs() }?.let { stepPts += it }
        AppGraph.detailed("frame", "dir" to stepDir, "ms" to ms, "pending_dropped" to stepsDropped.takeIf { it > 0 })
        stepsDropped = 0
        val next = stepQueued
        stepQueued = 0
        if (next != 0) frame(next, "queued")
    }

    fun enterFrameMode(src: String) {
        if (frameMode.value) return
        player.pause()
        frameMode.value = true
        AppGraph.log("player", "frame mode on ($src)")
    }

    fun leaveFrameMode(why: String) {
        if (!frameMode.value) return
        frameMode.value = false
        AppGraph.log("player", "frame mode off ($why)")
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
        const val SLOW_STEP_MS = 400L
        const val STEP_TIMEOUT_MS = 3_000L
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
