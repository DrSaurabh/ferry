package app.ferry.data

import android.content.Context
import app.ferry.player.ResumeRule

/**
 * Ph30 (design §5.5, B14 "always saved"): reading positions per book key (the book's SHA-256): `{spine, fraction,
 * textZoom}` + the chapter count, saved on each page turn and stop; a second file keeps where a PC book is (name +
 * URL path, as the video Continue row, B319) so the TV home's **Continue** row can open it again. Capped at
 * [ResumeRule.MAX_ENTRIES] (oldest saves dropped).
 */
class BookStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("books", Context.MODE_PRIVATE)
    private val items = ctx.getSharedPreferences("book_items", Context.MODE_PRIVATE)

    data class Pos(val spine: Int, val fraction: Float, val textZoom: Int, val savedAtMs: Long, val chapters: Int) {
        /** Book percent (0–100) as the footer and the state show it. */
        val percent: Int get() = BookMath.percent(spine, fraction, chapters)
    }

    fun get(key: String): Pos? = decode(sp.getString(key, null))

    @Synchronized
    fun save(key: String, pos: Pos, item: ResumeRule.Item? = null) {
        val saved = sp.all.mapNotNull { (k, v) -> decode(v as? String)?.let { k to it.savedAtMs } }.toMap()
        val e = sp.edit()
        val ie = items.edit()
        for (k in ResumeRule.evict(saved, key)) { e.remove(k); ie.remove(k) }
        e.putString(key, "${pos.spine};${pos.fraction};${pos.textZoom};${pos.savedAtMs};${pos.chapters}").apply()
        if (item != null) ie.putString(key, ResumeRule.encodeItem(item))
        ie.apply()
    }

    /** The Continue row's books (newest first): started, not finished, with a place on the PC. */
    @Synchronized
    fun continueList(max: Int = ResumeRule.CONTINUE_MAX): List<Triple<String, ResumeRule.Item, Pos>> {
        val known = items.all.mapNotNull { (k, v) -> ResumeRule.decodeItem(v as? String)?.let { k to it } }.toMap()
        return sp.all.mapNotNull { (k, v) -> decode(v as? String)?.let { k to it } }
            .filter { (k, p) -> k in known && BookMath.worthContinuing(p.spine, p.fraction, p.chapters) }
            .sortedByDescending { it.second.savedAtMs }
            .take(max)
            .map { (k, p) -> Triple(k, known.getValue(k), p) }
    }

    fun clear() {
        sp.edit().clear().commit()
        items.edit().clear().commit()
    }

    private fun decode(s: String?): Pos? {
        val p = s?.split(';') ?: return null
        if (p.size != 5) return null
        return Pos(
            p[0].toIntOrNull() ?: return null, p[1].toFloatOrNull() ?: return null, p[2].toIntOrNull() ?: return null,
            p[3].toLongOrNull() ?: return null, p[4].toIntOrNull() ?: return null,
        )
    }
}

/** Pure book arithmetic (design §5.5). */
object BookMath {
    const val ZOOM_MIN = 80
    const val ZOOM_MAX = 200
    const val ZOOM_STEP = 10
    /** A page turn scrolls 0.92 × the view height. */
    const val PAGE = 0.92f

    fun percent(spine: Int, fraction: Float, chapters: Int): Int =
        if (chapters <= 0) 0 else (((spine + fraction.coerceIn(0f, 1f)) / chapters) * 100).toInt().coerceIn(0, 100)

    fun worthContinuing(spine: Int, fraction: Float, chapters: Int): Boolean =
        (spine > 0 || fraction > 0.01f) && !(spine >= chapters - 1 && fraction >= 0.99f)

    fun clampZoom(z: Int) = z.coerceIn(ZOOM_MIN, ZOOM_MAX)
}
