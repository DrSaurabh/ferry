package app.ferry.core.cast

import app.ferry.core.FerryJson
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsKind
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2

/**
 * Ph35 (X2, design §4.1, M236(b)): what the phone's PC tab offers for the TV ("Play on TV" / "Show on TV") and the
 * `open` request it sends — the TV loads the PC's `fs/file` addresses itself, as its own Browse PC does. A video opens
 * with the folder's videos as its list (B17), a photo as a slideshow from it, a folder as the slideshow of its photos,
 * a PDF / text / book alone. Pure (`TvOpenTest`).
 */
object TvOpen {
    /**
     * The TV's server takes JSON bodies up to 64 KB (413 above; 2.1 TVs too). A longer list is cut to what fits, from
     * the chosen item on, then the ones before it ([Plan.cut] → the phone says so).
     */
    const val MAX_BODY = 60_000

    /** An `open` ready to send. [name] = what the person chose (file or folder); [cut] = there is more on the PC. */
    data class Plan(val request: ControlRequest, val name: String, val cut: Boolean = false, val needsV3: Boolean = false)

    /** What the picked files make together: all of one kind, or not showable in one go. */
    enum class Picks { Video, Show, Mixed, Nothing }

    /** The `open` kind of a PC file; null = the TV can't show it (a folder, a program, …). */
    fun castKind(kind: String): String? = when (kind) {
        FsKind.VIDEO -> CastRequest.VIDEO
        FsKind.PHOTO -> CastRequest.PHOTOS
        FsKind.PDF, FsKind.TEXT, FsKind.BOOK -> CastRequest.DOCUMENT
        else -> null
    }

    /** Several picks: only photos, or only videos; one document. [Picks.Nothing] = no pick is for the TV at all. */
    fun picks(kinds: List<String>): Picks {
        val k = kinds.map { castKind(it) }
        return when {
            k.all { it == null } -> Picks.Nothing
            k.distinct().size > 1 || (k[0] == CastRequest.DOCUMENT && k.size > 1) -> Picks.Mixed
            k[0] == CastRequest.VIDEO -> Picks.Video
            else -> Picks.Show
        }
    }

    /**
     * One file: a video / photo with the files of its kind in [siblings] (its folder) as the list, at its place.
     * [url] = the absolute address of an entry; [more] = the folder has entries that are not in [siblings].
     */
    fun one(e: FsEntry, siblings: List<FsEntry>, intervalMs: Long, more: Boolean = false, url: (FsEntry) -> String): Plan? {
        val kind = castKind(e.kind) ?: return null
        if (kind == CastRequest.DOCUMENT) return plan(kind, listOf(e), 0, e.name, false, intervalMs, url).copy(needsV3 = e.kind == FsKind.BOOK)
        val list = siblings.filter { it.kind == e.kind }
        val i = list.indexOfFirst { it.name == e.name }
        return if (i < 0) plan(kind, listOf(e), 0, e.name, false, intervalMs, url) else plan(kind, list, i, e.name, more, intervalMs, url)
    }

    /** The picked files (in the folder's order); one pick = [one]. null = nothing, or a mix ([picks]). */
    fun picked(picked: List<FsEntry>, siblings: List<FsEntry>, intervalMs: Long, more: Boolean = false, url: (FsEntry) -> String): Plan? {
        if (picked.size == 1) return one(picked[0], siblings, intervalMs, more, url)
        val p = picks(picked.map { it.kind })
        if (p != Picks.Video && p != Picks.Show) return null
        return plan(castKind(picked[0].kind)!!, picked, 0, picked[0].name, false, intervalMs, url)
    }

    /** A folder: the slideshow of its photos; null = it has none. */
    fun folder(name: String, entries: List<FsEntry>, intervalMs: Long, more: Boolean = false, url: (FsEntry) -> String): Plan? {
        val photos = entries.filter { it.kind == FsKind.PHOTO }
        return if (photos.isEmpty()) null else plan(CastRequest.PHOTOS, photos, 0, name, more, intervalMs, url)
    }

    /** A TV before 2.2 has no book reader: it would show an EPUB as text. */
    fun tvTooOld(p: Plan, st: TvStateV2?): Boolean = p.needsV3 && st != null && st.api < ControlV3.API

    /** B7 (CO201): an `open` built elsewhere (Browse › From PC), cut to what the TV takes in one go. */
    fun fit(r: ControlRequest): Plan {
        val list = r.items.orEmpty()
        val at = (r.start ?: 0).coerceIn(0, (list.size - 1).coerceAtLeast(0))
        val name = list.getOrNull(at)?.name ?: ""
        val (items, start) = if (list.isEmpty()) list to 0 else window(list, at)
        return Plan(r.copy(items = items, start = start), name, cut = items.size < list.size, needsV3 = name.endsWith(".epub", ignoreCase = true))
    }

    private fun plan(kind: String, list: List<FsEntry>, start: Int, name: String, more: Boolean, intervalMs: Long, url: (FsEntry) -> String): Plan {
        val (items, at) = window(list.map { item(it, url(it)) }, start)
        val req = ControlRequest(
            ControlRequest.OPEN, kind = kind, items = items, start = at, source = TvStateV2.SOURCE_PC,
            intervalMs = intervalMs.takeIf { kind == CastRequest.PHOTOS }, // the TV: with interval = a slideshow
        )
        return Plan(req, name, cut = more || items.size < list.size)
    }

    private fun item(e: FsEntry, url: String) = CastItem(
        url, e.name, "", e.size,
        takenMs = e.mtimeMs.takeIf { e.kind == FsKind.PHOTO && it > 0 }, // the TV's date line, as in its Browse PC
        mtimeMs = e.mtimeMs,
    )

    /** As many [items] as fit in [max] bytes of JSON: from [start] on, then before it; and [start]'s new index. */
    fun window(items: List<CastItem>, start: Int, max: Int = MAX_BODY): Pair<List<CastItem>, Int> {
        var left = max - 512 // the request around the list
        fun fits(i: Int): Boolean {
            left -= FerryJson.encodeToString(CastItem.serializer(), items[i]).toByteArray(Charsets.UTF_8).size + 1
            return left >= 0
        }
        var to = start
        while (to < items.size && (fits(to) || to == start)) to++
        var from = start
        if (to == items.size) while (from > 0 && fits(from - 1)) from--
        return items.subList(from, to).toList() to start - from
    }
}
