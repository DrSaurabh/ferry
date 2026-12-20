package app.ferry.data

import android.content.Context
import app.ferry.player.ResumeRule

/**
 * Video positions for "Resume from 12:34" (design §5.2, plan §1.3): a separate prefs file keyed `name|size|mtime`,
 * capped at [ResumeRule.MAX_ENTRIES] (the oldest saves are dropped). Main thread or any thread; `apply()` writes.
 * Ph28b (B319, design §5.1): a second file `resume_items` keeps what and where each video is (name + URL path on
 * the PC) for the TV home's **Continue** row; it follows the positions (evicted / removed together).
 */
class ResumeStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("resume", Context.MODE_PRIVATE)
    private val items = ctx.getSharedPreferences("resume_items", Context.MODE_PRIVATE)

    fun get(key: String): ResumeRule.Entry? = ResumeRule.decode(sp.getString(key, null))

    @Synchronized
    fun save(key: String, posMs: Long, durMs: Long, nowMs: Long = System.currentTimeMillis(), item: ResumeRule.Item? = null) {
        val saved = sp.all.mapNotNull { (k, v) -> ResumeRule.decode(v as? String)?.let { k to it.savedAtMs } }.toMap()
        val e = sp.edit()
        val ie = items.edit()
        for (k in ResumeRule.evict(saved, key)) { e.remove(k); ie.remove(k) }
        e.putString(key, ResumeRule.encode(ResumeRule.Entry(posMs.coerceAtLeast(0), durMs, nowMs))).apply()
        if (item != null) ie.putString(key, ResumeRule.encodeItem(item))
        ie.apply()
    }

    @Synchronized
    fun remove(key: String) {
        sp.edit().remove(key).apply()
        items.edit().remove(key).apply()
    }

    /** The Continue row's videos (newest first), with their saved positions. */
    @Synchronized
    fun continueList(): List<Triple<String, ResumeRule.Item, ResumeRule.Entry>> {
        val saved = sp.all.mapNotNull { (k, v) -> ResumeRule.decode(v as? String)?.let { k to it } }.toMap()
        val known = items.all.mapNotNull { (k, v) -> ResumeRule.decodeItem(v as? String)?.let { k to it } }.toMap()
        return ResumeRule.continueKeys(saved, known.keys).map { Triple(it, known.getValue(it), saved.getValue(it)) }
    }

    /** Tests start from a clean state. */
    fun clear() {
        sp.edit().clear().commit()
        items.edit().clear().commit()
    }
}
