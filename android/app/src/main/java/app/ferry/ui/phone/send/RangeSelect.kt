package app.ferry.ui.phone.send

/**
 * Long-press + drag selection (design §3.2, M216; Google Photos rule): the item the long-press starts on decides
 * the range's meaning — unselected → the range **becomes selected**, selected → the range **becomes unselected**.
 * Items between the start and the finger follow that rule; when the finger moves back, items that leave the range
 * get their state from before the drag again. A long-press without moving is a range of one (it toggles the start
 * item). Pure (JVM `RangeSelectTest`); the grid maps the finger to a cell index (day headers skipped).
 *
 * [cells] = the shown grid's ids in grid order (no headers); [base] = the picks when the drag started.
 */
data class RangeState(
    val cells: List<Long>,
    val base: Set<Long>,
    val anchor: Int,
    val current: Int,
    val select: Boolean,
) {
    /** The ids between the start and the finger (both included). */
    val range: List<Long> get() = cells.subList(minOf(anchor, current), maxOf(anchor, current) + 1)
}

sealed interface RangeEvent {
    /** Long-press on cell [index] (selection mode may or may not be on). */
    data class Start(val cells: List<Long>, val base: Set<Long>, val index: Int) : RangeEvent

    /** The finger is over cell [index] now (after a move or an auto-scroll). */
    data class Move(val index: Int) : RangeEvent
}

object RangeSelect {
    /** The next state; null in → only [RangeEvent.Start] starts one. An index outside [RangeState.cells] is ignored. */
    fun reduce(state: RangeState?, event: RangeEvent): RangeState? = when (event) {
        is RangeEvent.Start ->
            if (event.index !in event.cells.indices) state
            else RangeState(event.cells, event.base, event.index, event.index, select = event.cells[event.index] !in event.base)
        is RangeEvent.Move ->
            if (state == null || event.index !in state.cells.indices) state else state.copy(current = event.index)
    }

    /** The picks while (and after) the drag: [RangeState.base] with the range selected or unselected. */
    fun picks(state: RangeState, rank: Map<Long, Int>, single: Boolean = false): Set<Long> {
        if (single) {
            // The video cast picker keeps one pick: the item under the finger.
            val id = state.cells[state.current]
            return if (state.select) linkedSetOf(id) else LinkedHashSet()
        }
        val r = state.range
        return if (state.select) PickSet.addAll(state.base, r, rank) else PickSet.removeAll(state.base, r, rank)
    }
}
