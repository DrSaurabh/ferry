package app.ferry.ui.phone.send

/**
 * The Send tab's picks (design §3.2, plan §2.3 "PickSet (ordered by date)"): a set of MediaStore ids kept in the
 * library's order (newest first by DATE_MODIFIED, ties by id — the grid's order), so a range, a day or an album
 * selected in any order is sent in the order the user sees. Pure (JVM `PickSetTest`).
 *
 * [rank] = an id's position in the library (`Library.rank`); an id that is not in it (gone since the last load)
 * sorts last and is dropped by [prune].
 */
object PickSet {
    /** [ids] in library order (a new LinkedHashSet). */
    fun ordered(ids: Collection<Long>, rank: Map<Long, Int>): Set<Long> =
        ids.toHashSet().sortedWith(compareBy<Long> { rank[it] ?: Int.MAX_VALUE }.thenByDescending { it }).toCollection(LinkedHashSet())

    /** Tap in selection mode: in → out, out → in. [single] (the video cast picker) keeps one pick. */
    fun toggle(sel: Set<Long>, id: Long, single: Boolean, rank: Map<Long, Int>): Set<Long> {
        if (single) return if (id in sel) LinkedHashSet() else linkedSetOf(id)
        val out = HashSet(sel)
        if (!out.remove(id)) out.add(id)
        return ordered(out, rank)
    }

    /** "Select all" of a day or the album: adds every one of [ids]. */
    fun addAll(sel: Set<Long>, ids: Collection<Long>, rank: Map<Long, Int>): Set<Long> = ordered(sel + ids, rank)

    /** "Clear day": removes every one of [ids]. */
    fun removeAll(sel: Set<Long>, ids: Collection<Long>, rank: Map<Long, Int>): Set<Long> = ordered(sel - ids.toHashSet(), rank)

    /** After a reload: drops ids that are gone, keeps the order of the rest. */
    fun prune(sel: Set<Long>, rank: Map<Long, Int>): Set<Long> = ordered(sel.filter { it in rank }, rank)

    /** How many ids differ between [a] and [b] (the `pick n=` field). */
    fun changed(a: Set<Long>, b: Set<Long>): Int = (a - b).size + (b - a).size
}
