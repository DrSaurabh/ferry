package app.ferry.ui.phone.send

import android.app.Application
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.media.Album
import app.ferry.media.GridEntry
import app.ferry.media.MediaItem
import app.ferry.media.MediaPick
import app.ferry.media.MediaRepo
import app.ferry.media.PickerLogic
import app.ferry.media.PickerMode
import app.ferry.ui.common.MediaAccess
import app.ferry.ui.common.mediaAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Everything the picker shows, built off the main thread from one MediaStore load. */
data class Library(
    val items: List<MediaItem> = emptyList(),
    /** All photos: day headers + cells, newest first. */
    val recent: List<GridEntry> = emptyList(),
    val albums: List<Album> = emptyList(),
    val byId: Map<Long, MediaItem> = emptyMap(),
    /** An id's position in [items] (the [PickSet] order). */
    val rank: Map<Long, Int> = emptyMap(),
)

/** "7 picks cleared · Undo" (M233): the picks before the clear, shown for [UndoTime.ms]. */
data class Undo(val picks: Set<Long>)

/**
 * How long "N picks cleared · Undo" stays (M233: 5 s). B263: instrumented tests lengthen it ([ms] is a test hook,
 * like `homeNetworks.treatLoopbackAsForeign`; reset in `@After`): UiAutomator can need more than 5 s to see and tap it.
 */
object UndoTime {
    const val DEFAULT_MS = 5_000L
    @Volatile var ms = DEFAULT_MS
}

/**
 * The Send tab's state holder (design §3.1–§3.3, P21, B15; also the cast pickers'): the library (paged MediaStore
 * load), the shown album (null = All photos), the **picks** ([PickSet]: library order) — they survive the preview,
 * album switches, tab switches and rotation (an activity-scoped ViewModel) and are cleared only by ✕, Back in
 * selection mode (with Undo), or a started send — the open preview, a drag range in progress and each grid's scroll
 * position (B15). A ContentObserver marks the list stale; it reloads on the next resume.
 *
 * Logs (B20): `select.mode state=on|off via=longpress|day|all|preview|clear|back|sent|empty`, `pick op=add|remove|
 * range|all|clear|undo count=<total> n=<changed> src=grid|day|preview|bar|back|send`, `preview event=open|close
 * index= kind=`.
 */
class PickerViewModel(private val app: Application, val mode: PickerMode) : ViewModel() {
    private val repo = MediaRepo(app)
    val library = MutableStateFlow(Library())
    val loading = MutableStateFlow(false)
    val selection = MutableStateFlow<Set<Long>>(LinkedHashSet())
    /** The shown album's bucket id; null = All photos. */
    val album = MutableStateFlow<String?>(null)
    val access = MutableStateFlow<MediaAccess?>(null)
    /** The item the preview overlay shows; null = closed. */
    val preview = MutableStateFlow<Long?>(null)
    val undo = MutableStateFlow<Undo?>(null)

    private var range: RangeState? = null
    private val scroll = HashMap<String, Pair<Int, Int>>()
    private var albumGrid: Triple<Library, String, List<GridEntry>>? = null

    @Volatile private var stale = true
    private var loadJob: Job? = null
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            stale = true
        }
    }

    init {
        for (video in listOf(false, true)) {
            app.contentResolver.registerContentObserver(MediaRepo.collection(video), true, observer)
        }
    }

    override fun onCleared() {
        app.contentResolver.unregisterContentObserver(observer)
    }

    fun onResume() {
        val a = mediaAccess(app)
        val changed = a != access.value
        access.value = a
        if (stale || changed) reload()
    }

    private val tz: TimeZone get() = TimeZone.getDefault()

    /** "Today", "Yesterday", "Sat 28 Nov 2026" for a DATE_MODIFIED (seconds). */
    fun dayLabel(dateModifiedS: Long): String {
        val today = PickerLogic.day(System.currentTimeMillis() / 1000, tz)
        return when (PickerLogic.day(dateModifiedS, tz)) {
            today -> app.getString(R.string.picker_today)
            today - 1 -> app.getString(R.string.picker_yesterday)
            else -> SimpleDateFormat("EEE d MMM yyyy", Locale.getDefault()).format(Date(dateModifiedS * 1000))
        }
    }

    private fun reload() {
        stale = false
        loadJob?.cancel()
        loading.value = true
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            try {
                repo.load(mode, keepGoing = { isActive }) { items ->
                    val byId = items.associateBy { it.id }
                    val rank = HashMap<Long, Int>(items.size * 2).also { m -> items.forEachIndexed { i, it -> m[it.id] = i } }
                    library.value = Library(items, PickerLogic.withDayHeaders(items, tz) { _, s -> dayLabel(s) }, PickerLogic.albums(items), byId, rank)
                    selection.value = PickSet.prune(selection.value, rank)
                }
                AppGraph.log("picker", "loaded ${library.value.items.size} items, ${library.value.albums.size} albums " +
                    "in ${System.currentTimeMillis() - started} ms ($mode)")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // No media access (SecurityException) or a provider error: an empty picker, not a crash.
                AppGraph.log("picker", "media load failed: $e")
            } finally {
                loading.value = false
            }
        }
    }

    /** The grid of [album] (null = All photos): day headers + cells, newest first. */
    fun grid(lib: Library, album: String?): List<GridEntry> {
        if (album == null) return lib.recent
        albumGrid?.let { (l, a, g) -> if (l === lib && a == album) return g }
        val g = PickerLogic.withDayHeaders(lib.items.filter { it.bucketId == album }, tz) { _, s -> dayLabel(s) }
        albumGrid = Triple(lib, album, g)
        return g
    }

    fun openAlbum(bucketId: String?) {
        if (album.value == bucketId) return
        album.value = bucketId
        AppGraph.log("picker", "album ${bucketId ?: "all"}")
    }

    // ---------------------------------------------------------------- picks

    /** Sets the picks and logs `pick` (and `select.mode` when the mode starts or ends). */
    private fun setPicks(new: Set<Long>, op: String, src: String, onVia: String, offVia: String = "empty") {
        val old = selection.value
        selection.value = new
        val n = PickSet.changed(old, new)
        if (n == 0 && op != "clear") return
        AppGraph.event("pick", "op" to op, "count" to new.size, "n" to n, "src" to src)
        if (old.isEmpty() && new.isNotEmpty()) AppGraph.event("select.mode", "state" to "on", "via" to onVia)
        if (old.isNotEmpty() && new.isEmpty()) AppGraph.event("select.mode", "state" to "off", "via" to offVia)
    }

    /** A tap in selection mode, or the preview's tick. */
    fun toggle(id: Long, src: String) {
        val r = library.value.rank
        val new = PickSet.toggle(selection.value, id, mode.single, r)
        setPicks(new, if (id in new) "add" else "remove", src, onVia = src)
    }

    /** A day header's Select / Select all / Clear day, or the bar's Select all of the shown grid. */
    fun selectAll(ids: List<Long>, select: Boolean, src: String) {
        val r = library.value.rank
        val new = if (mode.single) selection.value else if (select) PickSet.addAll(selection.value, ids, r) else PickSet.removeAll(selection.value, ids, r)
        setPicks(new, if (select) "all" else "remove", src, onVia = src)
    }

    /** Long-press on cell [index] of [cells]: starts a range (a range of one until the finger moves, M216). */
    fun rangeStart(cells: List<Long>, index: Int) {
        range = RangeSelect.reduce(null, RangeEvent.Start(cells, selection.value, index))
        range?.let { selection.value = RangeSelect.picks(it, library.value.rank, mode.single) }
    }

    fun rangeMove(index: Int) {
        val s = range ?: return
        val next = RangeSelect.reduce(s, RangeEvent.Move(index)) ?: return
        if (next == s) return
        range = next
        selection.value = RangeSelect.picks(next, library.value.rank, mode.single)
    }

    /** The finger lifted: one `pick op=range` line for the whole drag. */
    fun rangeEnd() {
        val s = range ?: return
        range = null
        val new = selection.value
        selection.value = s.base // so setPicks sees the change from before the drag
        setPicks(new, if (s.range.size == 1) (if (s.select) "add" else "remove") else "range", "grid", onVia = "longpress")
    }

    /** ✕ in the selection bar (no question, design §3.2) or Back in selection mode (5 s Undo, M233). */
    fun clear(via: String) {
        val old = selection.value
        if (old.isEmpty()) return
        setPicks(LinkedHashSet(), "clear", via, onVia = via, offVia = via)
        undo.value = if (via == "back") Undo(old) else null
    }

    fun undoClear() {
        val u = undo.value ?: return
        undo.value = null
        setPicks(PickSet.prune(u.picks, library.value.rank), "undo", "back", onVia = "undo")
    }

    /** A send started: the picks are done (design §3.2). */
    fun sent() {
        undo.value = null
        preview.value = null
        if (selection.value.isNotEmpty()) setPicks(LinkedHashSet(), "clear", "send", onVia = "sent", offVia = "sent")
    }

    fun picks(): List<MediaPick> {
        val byId = library.value.byId
        return selection.value.mapNotNull { id -> byId[id]?.let { MediaPick(it.id, it.isVideo) } }
    }

    // ---------------------------------------------------------------- preview and scroll (B15)

    fun openPreview(item: MediaItem, index: Int) {
        preview.value = item.id
        AppGraph.event("preview", "event" to "open", "index" to index, "kind" to if (item.isVideo) "video" else "photo")
    }

    fun closePreview(index: Int?) {
        if (preview.value == null) return
        preview.value = null
        AppGraph.event("preview", "event" to "close", "index" to index)
    }

    fun scrollOf(album: String?): Pair<Int, Int> = scroll[album ?: ""] ?: (0 to 0)

    fun saveScroll(album: String?, index: Int, offset: Int) {
        scroll[album ?: ""] = index to offset
    }

    /** Leaving a cast picker (Back): the next visit starts empty on All photos; the loaded rows stay. */
    fun reset() {
        selection.value = LinkedHashSet()
        album.value = null
        preview.value = null
        undo.value = null
        range = null
        scroll.clear()
    }
}
