package app.ferry.ui.tv

import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.cast.CastStateMapper
import app.ferry.cast.Reachability
import app.ferry.core.model.CastRequest
import app.ferry.ui.nav.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * A cast from the phone on the TV (design §5.5, plan §4.10): the same player and slideshow screens as for the PC's
 * files, fed with the phone's URLs. The phone's controls arrive through [ControlBus] (playback in the player and
 * viewer themselves, next/prev of a video cast here); the remote's keys
 * work as usual [T5]; Back ends the cast. The state the phone polls is refreshed every 500 ms. If the phone's file
 * server stops answering for 10 s: "Lost connection to the phone" and back to Home.
 */
@Composable
fun TvCastScreen(show: CastSinkImpl.Show) {
    when (show.req.kind) {
        CastRequest.VIDEO -> CastVideo(show)
        CastRequest.DOCUMENT -> CastDoc(show)
        else -> CastPhotos(show)
    }
    LaunchedEffect(show.id) { watchPhone(show) }
}

@OptIn(UnstableApi::class)
@Composable
private fun CastVideo(show: CastSinkImpl.Show) {
    val items = show.req.items
    var index by remember(show.id) { mutableIntStateOf(show.req.start.coerceIn(0, items.size - 1)) }
    val item = items[index]
    // B17 (Ph28a): the phone's next/prev and the remote's ⏮/⏭ through the shared playlist rule (badge at the ends).
    val control = PlaylistControl.rememberControl(show.id, items.size, { index }) { index = it }
    key(show.id, index) {
        val screen = remember { Screen.TvPlayer(item.name, item.url, resumeKey = null) } // no resume for casts
        TvPlayerScreen(screen, publish = false, menu = TvMenuKind.CAST, onSkip = { control.skip(it, "remote") }, badge = control.badge) {
            CastSinkImpl.stop("Back on the TV")
        }
    }
    LaunchedEffect(show.id) {
        while (true) {
            val h = TvPlayerState.host
            if (h != null) {
                val p = h.player
                val ended = p.playbackState == Player.STATE_ENDED
                if (ended) Playlist.afterEnd(index, items.size)?.let { index = it } // several videos: the next one starts by itself
                val dur = p.duration.let { if (it == C.TIME_UNSET) -1L else it }
                CastSinkImpl.report(
                    show.id,
                    CastStateMapper.video(index, items.size, items[index].name, p.playWhenReady, ended, h.playbackError != null, p.currentPosition, dur),
                )
            }
            delay(500)
        }
    }
}

/** Ph17b (T8): one PDF / text file from the phone; the document screen publishes the state (`cast_doc`). */
@Composable
private fun CastDoc(show: CastSinkImpl.Show) {
    val item = show.req.items.first()
    if (Screen.TvDoc.isBook(item.name)) { // Ph30 (design §5.5): an EPUB from the phone opens in the book reader
        val book = remember(show.id) { Screen.TvBook(item.name, item.url, cast = true) }
        app.ferry.ui.reader.tv.TvBookScreen(book) { CastSinkImpl.stop("Back on the TV") }
        return
    }
    val screen = remember(show.id) { Screen.TvDoc(item.name, item.url, Screen.TvDoc.kindOf(item.name)) }
    app.ferry.ui.reader.tv.TvDocScreen(screen, cast = true) { CastSinkImpl.stop("Back on the TV") }
}

@Composable
private fun CastPhotos(show: CastSinkImpl.Show) {
    val photos = remember(show.id) { show.req.items.map { DateLine.photoOf(it) } } // CO10: taken_ms → the date line
    val screen = remember(show.id) { Screen.TvViewer(photos, show.req.start, slideshow = true) }
    TvViewerScreen(screen, onBack = { CastSinkImpl.stop("Back on the TV") }, intervalMs = show.req.intervalMs, publish = false, menu = TvMenuKind.CAST)
    LaunchedEffect(show.id) {
        while (true) {
            if (TvViewerState.open && TvViewerState.index >= 0) {
                CastSinkImpl.report(
                    show.id,
                    CastStateMapper.photos(TvViewerState.index, photos.size, TvViewerState.name, TvViewerState.playing, TvViewerState.intervalMs),
                )
            }
            delay(500)
        }
    }
}

/** Every 2 s a HEAD of the item on screen; nothing for 10 s → "Lost connection to the phone", Home (design §5.5). */
private suspend fun watchPhone(show: CastSinkImpl.Show) {
    val client = AppGraph.httpClient().newBuilder().callTimeout(3, TimeUnit.SECONDS).build()
    val watch = Reachability(SystemClock.elapsedRealtime(), LOST_MS)
    while (true) {
        delay(2_000)
        val i = CastSinkImpl.snapshot.index.coerceIn(0, show.req.items.size - 1)
        val url = show.req.items[i].url
        val ok = withContext(Dispatchers.IO) {
            try {
                client.newCall(Request.Builder().url(url).head().build()).execute().use { it.isSuccessful }
            } catch (e: IOException) {
                false
            } catch (e: IllegalArgumentException) { // not a valid URL (refused by the receiver already)
                false
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (ok) {
            watch.ok(now)
        } else if (watch.failed(now)) {
            AppGraph.log("cast", "the phone's file server has not answered for ${LOST_MS / 1000} s")
            Toast.makeText(AppGraph.app, R.string.lost_phone, Toast.LENGTH_LONG).show()
            CastSinkImpl.stop("lost the phone")
            return
        }
    }
}

private const val LOST_MS = 10_000L
