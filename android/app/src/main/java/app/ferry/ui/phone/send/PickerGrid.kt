package app.ferry.ui.phone.send

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.media.GridEntry
import app.ferry.media.MediaItem
import app.ferry.media.MediaThumb
import app.ferry.media.PickerLogic
import app.ferry.ui.common.Thumb
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.theme.FerryTokens
import coil.compose.AsyncImage
import kotlinx.coroutines.isActive

/** What instrumented tests read in-process (B57: UiAutomator's view of Compose lags): the grid's first visible item. */
object SendProbe {
    @Volatile var firstVisible = -1
    @Volatile var firstVisibleOffset = 0
    @Volatile var dragging = false
    /** The shown picker is in selection mode (a tap toggles instead of opening the preview). */
    @Volatile var selecting = false
    /** The shown picker's pick count. */
    @Volatile var picks = 0
}

/**
 * The Send tab's grid (design §3.1–§3.2, M216): 4 columns (3 below 360 dp), 2 dp gaps, square tiles, day headers
 * with Select / Select all / Clear day, video duration bottom-right. **One** gesture detector for the whole grid
 * (M216): tap → [onTap] (the caller opens the preview or toggles), long-press → a range starts at that cell
 * ([onRangeStart]), dragging moves its end ([onRangeMove]; day headers are skipped), lifting ends it
 * ([onRangeEnd]). While a drag selection runs the grid's own scrolling is off and only the auto-scroll moves it
 * (finger within 64 dp of the top/bottom edge, speed ∝ depth, at most 20 dp per frame).
 */
@Composable
fun PickerGrid(
    entries: List<GridEntry>,
    sel: Set<Long>,
    selecting: Boolean,
    state: LazyGridState,
    tag: String,
    onTap: (item: MediaItem, index: Int) -> Unit,
    onRangeStart: (cells: List<Long>, index: Int) -> Unit,
    onRangeMove: (index: Int) -> Unit,
    onRangeEnd: () -> Unit,
    onDay: (ids: List<Long>, select: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cells = remember(entries) { entries.mapNotNull { (it as? GridEntry.Cell)?.item?.id } }
    val byKey = remember(entries) {
        HashMap<String, Pair<MediaItem, Int>>().also { m ->
            var i = 0
            for (e in entries) if (e is GridEntry.Cell) m[e.key] = e.item to i++
        }
    }
    // Each header's ids (the day's cells up to the next header).
    val days = remember(entries) {
        HashMap<String, List<Long>>().also { m ->
            var key: String? = null
            var ids = ArrayList<Long>()
            for (e in entries) {
                when (e) {
                    is GridEntry.Header -> { key?.let { m[it] = ids }; key = e.key; ids = ArrayList() }
                    is GridEntry.Cell -> ids.add(e.item.id)
                }
            }
            key?.let { m[it] = ids }
        }
    }
    androidx.compose.runtime.SideEffect {
        SendProbe.selecting = selecting
        SendProbe.picks = sel.size
    }
    val cur by rememberUpdatedState(Triple(cells, byKey, selecting))
    val tap by rememberUpdatedState(onTap)
    val start by rememberUpdatedState(onRangeStart)
    val move by rememberUpdatedState(onRangeMove)
    val end by rememberUpdatedState(onRangeEnd)
    var dragging by remember { mutableStateOf(false) }
    var finger by remember { mutableStateOf<Offset?>(null) }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val edge = with(density) { 64.dp.toPx() }
    val maxStep = with(density) { 20.dp.toPx() }

    // The detector below is started once (pointerInput(Unit)): it must read the grid state shown *now* — each album
    // has its own LazyGridState (B15), and a stale one maps the finger to the old album's cells.
    val grid by rememberUpdatedState(state)

    /** The cell under [p] (grid coordinates): its key, or null over a header, a gap or outside. */
    fun hit(p: Offset): String? = grid.layoutInfo.visibleItemsInfo.firstOrNull {
        p.x >= it.offset.x && p.x < it.offset.x + it.size.width && p.y >= it.offset.y && p.y < it.offset.y + it.size.height
    }?.key as? String

    // Auto-scroll while a drag selection runs (M216: the grid's own scrolling is off meanwhile).
    LaunchedEffect(dragging) {
        if (!dragging) return@LaunchedEffect
        while (isActive) {
            withFrameNanos { }
            val f = finger ?: continue
            val h = grid.layoutInfo.viewportSize.height.toFloat()
            val step = when {
                f.y < edge -> -maxStep * ((edge - f.y) / edge).coerceIn(0f, 1f)
                f.y > h - edge -> maxStep * ((f.y - (h - edge)) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            if (step != 0f) {
                grid.scrollBy(step)
                hit(f)?.let { k -> cur.second[k]?.second }?.let { move(it) }
            }
        }
    }
    LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }.collect { (i, o) ->
            SendProbe.firstVisible = i
            SendProbe.firstVisibleOffset = o
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val columns = if (maxWidth < 360.dp) 3 else 4
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = state,
            userScrollEnabled = !dragging,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize().testTag(tag).pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val long = awaitLongPressOrCancellation(down.id)
                    if (long == null) {
                        // A tap: the finger lifted before the long-press time, nothing (scrolling) consumed it.
                        val up = currentEvent.changes.firstOrNull { it.id == down.id }
                        if (up != null && !up.pressed && !up.isConsumed) {
                            hit(up.position)?.let { k -> cur.second[k] }?.let { (item, i) -> tap(item, i) }
                        }
                        return@awaitEachGesture
                    }
                    val index = hit(long.position)?.let { k -> cur.second[k]?.second } ?: return@awaitEachGesture
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    start(cur.first, index)
                    dragging = true
                    SendProbe.dragging = true
                    finger = long.position
                    try {
                        // Our own loop on the Initial pass: the moves are consumed before the grid's scrolling sees
                        // them, so it can't take the gesture over before `userScrollEnabled = false` applies (M216).
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == long.id } ?: break
                            if (!ch.pressed) {
                                ch.consume()
                                break
                            }
                            finger = ch.position
                            hit(ch.position)?.let { k -> cur.second[k]?.second }?.let { move(it) }
                            ch.consume()
                        }
                    } finally {
                        dragging = false
                        SendProbe.dragging = false
                        finger = null
                        end()
                    }
                }
            },
        ) {
            items(
                entries,
                key = { it.key },
                span = { if (it is GridEntry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { if (it is GridEntry.Header) 0 else if ((it as GridEntry.Cell).item.isVideo) 2 else 1 },
            ) { e ->
                when (e) {
                    is GridEntry.Header -> DayHeader(e, days[e.key].orEmpty(), sel, selecting, onDay)
                    is GridEntry.Cell -> {
                        val i = byKey[e.key]?.second ?: 0
                        Cell(e.item, if (selecting) e.item.id in sel else null,
                            onTap = { tap(e.item, i) },
                            onLong = { start(cells, i); end() })
                    }
                }
            }
        }
    }
}

@Composable
private fun DayHeader(h: GridEntry.Header, ids: List<Long>, sel: Set<Long>, selecting: Boolean, onDay: (List<Long>, Boolean) -> Unit) {
    val all = ids.isNotEmpty() && sel.containsAll(ids)
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(h.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        val label = when {
            !selecting -> R.string.picker_day_select
            all -> R.string.picker_clear_day
            else -> R.string.picker_select_all
        }
        TextButton(onClick = onClickLogged("picker.day") { onDay(ids, !all) }, Modifier.testTag("day-" + h.day)) {
            Text(stringResource(label), color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** One tile: [selected] null = not in selection mode, false/true = the ring / the cyan tick ([Thumb]). */
@Composable
private fun Cell(m: MediaItem, selected: Boolean?, onTap: () -> Unit, onLong: () -> Unit) {
    Thumb(
        Modifier.aspectRatio(1f).semantics {
            contentDescription = m.name
            if (selected != null) toggleableState = ToggleableState(selected)
            // TalkBack: the same two actions as the touch gestures (the grid's detector has no semantics).
            onClick { onTap(); true } // tap-id: logged as `preview event=open` / `pick op=`
            onLongClick { onLong(); true } // tap-id: logged as `pick op=` / `select.mode`
        },
        selected = selected,
    ) {
        AsyncImage(
            model = MediaThumb(m.id, m.isVideo),
            contentDescription = null,
            imageLoader = AppGraph.thumbnails,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer),
        )
        if (m.isVideo) {
            Surface(color = FerryTokens.scrim, contentColor = MaterialTheme.colorScheme.onSurface, shape = FerryTokens.shapeXs,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)) {
                    Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = null, modifier = Modifier.size(14.dp))
                    Text(PickerLogic.duration(m.durationMs), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
