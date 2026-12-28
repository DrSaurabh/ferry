package app.ferry.ui.tv

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import app.ferry.ui.nav.Screen
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.size.Precision
import kotlinx.coroutines.delay
import okhttp3.Call
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import app.ferry.ui.theme.FerryTokens

/** One photo of the viewer: [url] absolute, [key] = `name|size|mtime` (cache key); [dateMs] for the date line (T10, B177). */
data class TvPhoto(val name: String, val url: String, val key: String, val dateMs: Long? = null)

/** CO10 (Ph28b): the date line for casts — each cast item's `taken_ms`; the switch only when a photo has a date. */
object DateLine {
    fun photoOf(c: app.ferry.core.model.CastItem) = TvPhoto(c.name, c.url, key = c.url, dateMs = c.takenMs?.takeIf { it > 0 })

    fun available(photos: List<TvPhoto>): Boolean = photos.any { (it.dateMs ?: 0L) > 0L }
}

/**
 * Photo viewer and slideshow (design §5.3 [T3], plan §4.10): full-screen photo decoded at screen size (Coil, EXIF
 * orientation honoured), 300 ms cross-fade (T10), the next 2 photos preloaded. Slideshow: auto-advance every 3/5/10 s
 * (default 5; **Up / Down** on the remote change it and the TV remembers it, audit O8), looping; OK / Play-Pause pause and resume; Left/Right previous/next (that photo then gets
 * a full interval before the slideshow moves on, B76); overlay "3 / 24 · name" for 2 s after each key and photo
 * change. A photo that can't be decoded shows "Can't show this photo" and the slideshow moves on after 2 s [A20].
 * The viewer (OK on one photo) is the same screen, started paused at that photo. Keys through [TvKeys] (B74).
 *
 * A cast from the phone (Ph9, design §5.5) uses the same screen with the phone's [intervalMs]. The phone's commands
 * (toggle / play / pause / next / prev / interval; 2.1: shuffle / date_line, T10) arrive through
 * [ControlBus] for a cast and, from 2.1, for the outbox viewer too [H64]; the remote's keys keep working [T5].
 * [publish] = this screen's state v2 (`viewer`, source pc); a cast's state comes from the cast screen.
 */
@Composable
fun TvViewerScreen(
    s: Screen.TvViewer,
    onBack: () -> Unit,
    intervalMs: Long? = null,
    publish: Boolean = true,
    menu: TvMenuKind = TvMenuKind.PHOTOS,
) {
    val ctx = LocalContext.current
    val photos = s.photos
    val n = photos.size
    var index by remember(s) { mutableIntStateOf(s.start.coerceIn(0, (n - 1).coerceAtLeast(0))) }
    var playing by remember(s) { mutableStateOf(s.slideshow) }
    var restart by remember(s) { mutableIntStateOf(0) } // a key press restarts the timer of the current photo
    var overlay by remember(s) { mutableIntStateOf(0) } // bumped → the overlay shows for 2 s
    var overlayShown by remember { mutableStateOf(false) }
    var intervalShown by remember(s) { mutableStateOf(false) } // the overlay also names the interval (after Up / Down)
    val failed = remember(s) { mutableStateMapOf<Int, Boolean>() }
    var interval by remember(s) { mutableLongStateOf(intervalMs ?: (AppGraph.prefs.slideshowSeconds.coerceIn(1, 60) * 1000L)) }
    val dm = ctx.resources.displayMetrics
    val (w, h) = dm.widthPixels to dm.heightPixels
    val loader = remember { TvViewerImages.loader(ctx) }
    var viewSize by remember { mutableStateOf(w.toFloat() to h.toFloat()) }

    // Ph17a (design §3, T7, R8): zoom of the photo; zooming pauses the slideshow (R10), another photo resets it.
    val zoom = remember(s) { TvZoom(if (s.slideshow) "tv_slideshow" else "tv_viewer") { if (playing) { playing = false; overlay++ } } }
    zoom.Shown()

    fun go(to: Int, how: String) {
        if (n == 0) return
        val next = ((to % n) + n) % n
        if (next != index) zoom.reset()
        index = next
        TvViewerState.moved(index, photos[index].name, how)
        AppGraph.detailed("slide", "event" to how, "i" to index, "n" to n)
    }

    DisposableEffect(s) {
        TvViewerState.open(n, s.slideshow)
        TvViewerState.dateAvailable = DateLine.available(photos)
        if (n > 0) TvViewerState.moved(index, photos[index].name, "open")
        AppGraph.log("tv", "viewer: $n photos from ${s.start}, slideshow=${s.slideshow}, ${interval / 1000} s")
        onDispose { TvViewerState.close() }
    }
    LaunchedEffect(playing) { TvViewerState.playing = playing }
    LaunchedEffect(interval) { TvViewerState.intervalMs = interval }
    // The phone's Remote (cast, and the outbox viewer from 2.1): the same actions as the remote's keys.
    var shuffle by remember(s) { mutableStateOf(false) }
    var dateLine by remember(s) { mutableStateOf(false) }
    val order = remember(s) { SlideshowOrder(n) } // Ph17b (T10): shuffled rounds without repeats
    fun setShuffle(on: Boolean, src: String) {
        if (on && !shuffle) {
            order.newRound(index)
            TvViewerState.shuffleFrom = index
            TvViewerState.shuffleAtMs = SystemClock.uptimeMillis()
        }
        shuffle = on
        TvViewerState.shuffle = on
        AppGraph.detailed("slide", "event" to if (on) "shuffle_on_$src" else "shuffle_off_$src")
    }
    fun setDateLine(on: Boolean, src: String) {
        dateLine = on
        TvViewerState.dateLine = on
        AppGraph.detailed("slide", "event" to if (on) "date_on_$src" else "date_off_$src")
    }
    fun nextIndex() = if (shuffle) order.next(index, true) else index + 1
    ControlBus.Accept(*ControlBus.VIEWER, ControlRequest.ZOOM)
    LaunchedEffect(s) {
        ControlBus.requests.collect { c ->
            when (c.action) {
                ControlRequest.ZOOM -> zoom.control(c)
                ControlRequest.TOGGLE -> { playing = !playing; overlay++ }
                ControlRequest.PLAY -> { playing = true; overlay++ }
                ControlRequest.PAUSE -> { playing = false; overlay++ }
                ControlRequest.NEXT -> { go(nextIndex(), "phone"); restart++ }
                ControlRequest.PREV -> { go(index - 1, "phone"); restart++ }
                ControlRequest.INTERVAL -> c.intervalMs?.takeIf { it > 0 }?.let { interval = it; restart++; overlay++ }
                ControlRequest.SHUFFLE -> setShuffle(c.on == true, "phone")
                ControlRequest.DATE_LINE -> setDateLine(c.on == true, "phone")
                else -> {}
            }
            Unit
        }
    }
    if (publish) {
        val part = TvStateV2(
            screen = TvStateV2.SCREEN_VIEWER, kind = CastRequest.PHOTOS, source = TvStateV2.SOURCE_PC,
            title = photos.getOrNull(index)?.name, index = index, count = n, playing = playing && n > 1,
            intervalMs = interval, shuffle = shuffle, dateLine = dateLine, zoom = zoom.info(),
            dateAvailable = DateLine.available(photos),
        )
        TvStates.Publish("viewer", part)
    }
    // Auto-advance; a photo that failed moves on after the message's 2 s [A20].
    LaunchedEffect(index, playing, restart, failed[index], interval) {
        if (!playing || n < 2) return@LaunchedEffect
        if (failed[index] == true) {
            delay(2_000)
            go(nextIndex(), "skip")
        } else {
            delay(interval)
            go(nextIndex(), "auto")
        }
    }
    // Preload the next 2 at screen size (same memory key as the shown photo, so the switch is instant).
    LaunchedEffect(index) {
        for (k in 1..2) if (n > k) loader.enqueue(TvViewerImages.request(ctx, photos[(index + k) % n], w, h))
    }
    LaunchedEffect(index) { overlay++ }
    LaunchedEffect(overlay) {
        overlayShown = true
        TvViewerState.overlayVisible = true
        delay(2_000)
        overlayShown = false
        intervalShown = false
        TvViewerState.overlayVisible = false
    }
    KeepScreenOn.Pinned(active = playing && n > 1) // paused or a single photo: the 30-minute rule (audit O4)
    BackHandler { if (zoom.mode) zoom.leaveMode() else onBack() } // zoom mode → Back leaves it, keeping the zoom

    /** Up / Down in a slideshow: 3 → 5 → 10 s per photo (audit O8, H6); the TV remembers it for its own slideshows. */
    fun stepInterval(up: Boolean) {
        val next = SlideshowIntervals.step((interval / 1000).toInt(), up)
        interval = next * 1000L
        if (intervalMs == null) AppGraph.prefs.slideshowSeconds = next // a cast keeps the phone's default apart
        intervalShown = true
        restart++
        overlay++
        AppGraph.log("tv", "slideshow: $next s per photo")
        AppGraph.detailed("slide", "event" to "interval_${next}s")
    }

    // The Menu (M22): Zoom, Slideshow speed (3 → 5 → 10 s, then 3 again), Shuffle, Date (T10), Feedback. A cast from the phone: Feedback only (M22 "cast screens").
    val res = ctx.resources
    fun onOff(b: Boolean) = res.getString(if (b) R.string.tv_on else R.string.tv_off)
    TvMenu.Items(
        if (menu == TvMenuKind.CAST) "tv_cast" else if (s.slideshow) "tv_slideshow" else "tv_viewer",
        menu,
        label = { item ->
            when (item) {
                TvMenuItem.SPEED -> res.getString(R.string.tv_menu_speed_value, (interval / 1000).toInt())
                TvMenuItem.SHUFFLE -> res.getString(R.string.tv_menu_shuffle_value, onOff(shuffle))
                TvMenuItem.DATE -> res.getString(R.string.tv_menu_date_value, onOff(dateLine))
                else -> null
            }
        },
    ) { item ->
        when (item) {
            TvMenuItem.ZOOM -> zoom.enterMode("remote")
            TvMenuItem.SPEED -> {
                val cur = (interval / 1000).toInt()
                val next = SlideshowIntervals.CHOICES.firstOrNull { it > cur } ?: SlideshowIntervals.CHOICES.first()
                interval = next * 1000L
                if (intervalMs == null) AppGraph.prefs.slideshowSeconds = next
                restart++
                AppGraph.detailed("slide", "event" to "interval_${next}s")
            }
            TvMenuItem.SHUFFLE -> setShuffle(!shuffle, "remote")
            TvMenuItem.DATE -> setDateLine(!dateLine, "remote")
            else -> {} // WRONG, ABOUT: the menu itself; SORT, SLIDESHOW: explorer only
        }
    }
    TvKeys.Handle { e ->
        val down = e.action == KeyEvent.ACTION_DOWN
        val first = down && e.repeatCount == 0
        val code = e.keyCode
        when {
            zoom.key(e) -> true // zoom mode: arrows pan, ⏪/⏩ zoom, OK fit
            TvKeys.isOk(code) || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { if (first) { playing = !playing; overlay++ }; true }
            code == KeyEvent.KEYCODE_MEDIA_PLAY -> { if (first) { playing = true; overlay++ }; true }
            code == KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (first) { playing = false; overlay++ }; true }
            code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_NEXT ->
                { if (down) { go(nextIndex(), "key"); restart++ }; true }
            code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_MEDIA_REWIND || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS ->
                { if (down) { go(index - 1, "key"); restart++ }; true }
            code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (first) { if (s.slideshow) stepInterval(up = code == KeyEvent.KEYCODE_DPAD_UP) else overlay++ }
                true
            }
            else -> false
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).clipToBounds().testTag("tv-viewer")
            .onSizeChanged { viewSize = it.width.toFloat() to it.height.toFloat() },
    ) {
        if (n > 0) {
            Crossfade(targetState = index, animationSpec = tween(CROSSFADE_MS), label = "photo") { i -> // T10: ≤ 300 ms
                Box(Modifier.fillMaxSize()) {
                    if (failed[i] == true) {
                        val line = stringResource(if (heifUnsupported(photos[i].name)) R.string.cant_show_format else R.string.cant_show_photo)
                        Text(
                            line,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.align(Alignment.Center).testTag("tv-viewer-message"),
                        )
                        DisposableEffect(i) {
                            TvViewerState.failedShown += photos[i].name
                            TvViewerState.messageVisible = true
                            onDispose { TvViewerState.messageVisible = false }
                        }
                    } else {
                        AsyncImage(
                            model = TvViewerImages.request(ctx, photos[i], w, h),
                            contentDescription = photos[i].name,
                            imageLoader = loader,
                            contentScale = ContentScale.Fit,
                            onSuccess = {
                                TvViewerState.shown += photos[i].name
                                val px = it.painter.intrinsicSize
                                if (i == index && px.isSpecified) zoom.setSizes(viewSize.first, viewSize.second, px.width, px.height)
                            },
                            onError = {
                                AppGraph.log("tv", "can't show ${TvLook.logName(photos[i].name, photos[i].url) ?: "a photo"}: ${it.result.throwable}")
                                failed[i] = true
                            },
                            modifier = Modifier.fillMaxSize().then(
                                if (i == index) {
                                    Modifier.graphicsLayer(
                                        scaleX = zoom.state.scale, scaleY = zoom.state.scale,
                                        translationX = zoom.state.offsetX, translationY = zoom.state.offsetY,
                                    )
                                } else Modifier,
                            ),
                        )
                    }
                }
            }
        }
        ZoomBadge(zoom)
        // Ph17b (T10): the date line (the file's date, B177) while switched on in the Menu or from the phone.
        val date = photos.getOrNull(index)?.dateMs?.takeIf { dateLine && it > 0 }?.let { dateText(it) }
        DisposableEffect(date) {
            TvViewerState.dateShown = date
            onDispose { TvViewerState.dateShown = null }
        }
        if (date != null) {
            Text(
                date,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 48.dp, vertical = 27.dp)
                    .background(FerryTokens.scrim, FerryTokens.shapeXs).padding(10.dp).testTag("tv-viewer-date"),
            )
        }
        if (overlayShown && n > 0) {
            val paused = if (playing) "" else "  ·  " + stringResource(R.string.cast_paused) // text, not ⏸ (emoji on some fonts)
            val every = if (intervalShown) "  ·  " + stringResource(R.string.tv_slideshow_every, (interval / 1000).toInt()) else ""
            Text(
                "${index + 1} / $n  ·  ${photos[index].name}$paused$every",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 48.dp, vertical = 27.dp)
                    .background(FerryTokens.scrim, FerryTokens.shapeXs).padding(10.dp).testTag("tv-viewer-overlay"),
            )
        }
    }
}

/** The slideshow's cross-fade (T10: ≤ 300 ms; 2.0 had 400 ms). */
const val CROSSFADE_MS = 300

/** "12 March 2025" in the TV's language. */
private fun dateText(ms: Long): String =
    java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(java.util.Date(ms))

/** HEIC/HEIF is decoded by the platform only from Android 9 (design §5.3). */
private fun heifUnsupported(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return (ext == "heic" || ext == "heif") && Build.VERSION.SDK_INT < 28
}

/**
 * The viewer's image loader (plan §4.10): built like the thumbnails' one ([TvThumbnails]) — the shared OkHttp client
 * looked up per call [PR19] — with a memory cache only: originals are 5–15 MB and a Fire TV Stick has little storage.
 */
object TvViewerImages {
    @Volatile private var loader: ImageLoader? = null

    fun loader(ctx: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(ctx.applicationContext)
            .callFactory(Call.Factory { request -> AppGraph.httpClient().newCall(request) })
            .memoryCache { MemoryCache.Builder(ctx.applicationContext).maxSizePercent(0.25).build() }
            .diskCache(null)
            .respectCacheHeaders(false)
            .build()
            .also { loader = it }
    }

    fun request(ctx: Context, p: TvPhoto, w: Int, h: Int): ImageRequest = ImageRequest.Builder(ctx)
        .data(p.url)
        .size(w, h)
        .precision(Precision.INEXACT)
        .memoryCacheKey("${p.key}|${w}x$h")
        .build()
}

/** The slideshow's seconds per photo (H6): 3 / 5 / 10; Up = next longer, Down = next shorter, no wrap-around. */
object SlideshowIntervals {
    val CHOICES = listOf(3, 5, 10)

    fun step(currentSeconds: Int, up: Boolean): Int =
        if (up) CHOICES.firstOrNull { it > currentSeconds } ?: CHOICES.last()
        else CHOICES.lastOrNull { it < currentSeconds } ?: CHOICES.first()
}

/**
 * The viewer on screen (B69: app state, not a Compose test rule). **Not only for tests** (audit O11): a cast's
 * state for the phone is read from [open], [index], [name], [playing] and [intervalMs] (`TvCastScreen`). [moves],
 * [shown], [failedShown] and the two `…Visible` flags are test evidence; [moves] keeps the last [MAX_MOVES] only.
 */
object TvViewerState {
    const val MAX_MOVES = 200

    class Move(val index: Int, val name: String, val how: String, val atMs: Long) {
        override fun toString() = "$how→$index($name)@$atMs"
    }

    @Volatile var open = false
    @Volatile var count = 0
    @Volatile var slideshow = false
    @Volatile var playing = false
    @Volatile var intervalMs = 0L
    /** Shuffle / date line (T10; from the Menu or the phone) and the date line's text on screen (null = none). */
    @Volatile var shuffle = false
    @Volatile var dateLine = false
    @Volatile var dateShown: String? = null
    /** CO10: does any photo on show have a date (state `date_available`)? */
    @Volatile var dateAvailable = false
    /** Tests (B178): the photo on screen and the time when shuffle was switched on (its first round starts there). */
    @Volatile var shuffleFrom = -1
    @Volatile var shuffleAtMs = 0L
    @Volatile var index = -1
    @Volatile var name: String? = null
    @Volatile var overlayVisible = false
    @Volatile var messageVisible = false
    val moves = CopyOnWriteArrayList<Move>()
    val shown = CopyOnWriteArraySet<String>()
    val failedShown = CopyOnWriteArraySet<String>()

    fun open(n: Int, slideshow: Boolean) {
        open = true
        shuffle = false
        dateLine = false
        count = n
        this.slideshow = slideshow
        playing = slideshow
        moves.clear()
    }

    fun moved(i: Int, name: String, how: String) {
        index = i
        this.name = name
        moves += Move(i, name, how, SystemClock.uptimeMillis())
        while (moves.size > MAX_MOVES) moves.removeAt(0) // a slideshow left running must not grow this for ever (O11)
    }

    /**
     * [shown]/[failedShown] are emptied here, not in [open]: a photo already in the memory cache reports success while
     * the screen is first composed, before the screen's own effect calls [open].
     */
    fun close() {
        shown.clear()
        failedShown.clear()
        open = false
        overlayVisible = false
        messageVisible = false
    }
}
