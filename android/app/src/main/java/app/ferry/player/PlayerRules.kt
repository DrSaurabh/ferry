package app.ferry.player

import java.util.Locale

/**
 * Resume rule of the TV player (design §5.2 [A12], plan §4.10): the position is saved every 5 s and on stop, keyed by
 * `name|size|mtime`; reopening offers "Resume from 12:34" only if the saved position is more than 30 s in and more
 * than 30 s before the end. Pure Kotlin (`ResumeRuleTest`).
 */
object ResumeRule {
    const val EDGE_MS = 30_000L
    const val MAX_ENTRIES = 200

    /** A saved position; [durMs] ≤ 0 = the duration was not known yet. */
    data class Entry(val posMs: Long, val durMs: Long, val savedAtMs: Long)

    fun key(name: String, size: Long, mtime: Long?): String = "$name|$size|${mtime ?: 0}"

    /** Offer "Resume from …"? (An unknown duration only needs the 30 s at the start.) */
    fun offer(posMs: Long, durMs: Long): Boolean =
        posMs > EDGE_MS && (durMs <= 0 || posMs < durMs - EDGE_MS)

    fun encode(e: Entry): String = "${e.posMs};${e.durMs};${e.savedAtMs}"

    fun decode(s: String?): Entry? {
        val p = s?.split(';') ?: return null
        if (p.size != 3) return null
        val pos = p[0].toLongOrNull() ?: return null
        val dur = p[1].toLongOrNull() ?: return null
        val at = p[2].toLongOrNull() ?: return null
        return if (pos < 0) null else Entry(pos, dur, at)
    }

    /**
     * The keys to drop so that at most [max] entries remain after [adding] is stored: the oldest saves first.
     * [saved] maps key → time saved.
     */
    fun evict(saved: Map<String, Long>, adding: String, max: Int = MAX_ENTRIES): List<String> {
        val others = saved.filterKeys { it != adding }
        val over = others.size + 1 - max
        if (over <= 0) return emptyList()
        return others.entries.sortedWith(compareBy({ it.value }, { it.key })).take(over).map { it.key }
    }

    // Ph28b (B14, design §5.6 [H132]): the position is saved on every stop and every 10 s while playing; a video
    // watched to 95 % or more is cleared; play / toggle from the phone, OK or Play on the remote answer "Resume?".
    const val TICK_MS = 10_000L
    const val CONTINUE_MAX = 10

    /** Watched (≥ 95 % of a known duration): the saved position is cleared. */
    fun watched(posMs: Long, durMs: Long): Boolean = durMs > 0 && posMs * 100 >= durMs * 95

    /** What a stop does with the saved position: true = save [posMs], false = clear it. */
    fun keepAfterStop(ended: Boolean, posMs: Long, durMs: Long): Boolean = !ended && !watched(posMs, durMs)

    /** The phone's actions that count as "Resume" while the question is open (B14). */
    fun answersResume(action: String): Boolean = action == "toggle" || action == "play"

    /** Where a video is, for the TV home's Continue row (B319): its URL path on the PC (the PC's address may change). */
    data class Item(val name: String, val path: String)

    fun pathOf(url: String): String = url.replaceFirst(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/]*"), "").ifEmpty { "/" }

    fun encodeItem(i: Item): String = "${i.path}\n${i.name}"

    fun decodeItem(s: String?): Item? {
        val p = s?.split('\n', limit = 2) ?: return null
        if (p.size != 2 || !p[0].startsWith("/") || p[1].isEmpty()) return null
        return Item(p[1], p[0])
    }

    /** The Continue row (design §5.1): saved videos that would offer "Resume from …", newest first, at most [max]. */
    fun continueKeys(saved: Map<String, Entry>, withItem: Set<String>, max: Int = CONTINUE_MAX): List<String> =
        saved.entries.filter { it.key in withItem && offer(it.value.posMs, it.value.durMs) }
            .sortedWith(compareByDescending<Map.Entry<String, Entry>> { it.value.savedAtMs }.thenBy { it.key })
            .take(max).map { it.key }

    /** "0:40", "12:34", "1:02:03". */
    fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
    }
}

/**
 * A short codec name for "This TV can't play this video format (HEVC)" / "…sound (DTS)" [A12]: from the track's
 * `codecs` string if it is a plain name, else from its MIME type ("audio/vnd.dts" → "DTS", "video/hevc" → "HEVC").
 */
object CodecName {
    fun of(sampleMimeType: String?, codecs: String?): String {
        val mime = sampleMimeType?.substringAfter('/')?.removePrefix("x-")?.removePrefix("vnd.")
        if (!mime.isNullOrBlank()) return mime.uppercase(Locale.US)
        val c = codecs?.substringBefore(',')?.substringBefore('.')
        return if (c.isNullOrBlank()) "unknown" else c.uppercase(Locale.US)
    }
}

/**
 * Which line the TV shows for a video that does not play (design M24, U7). A decoder error on a video larger than
 * the TV's hardware decoders take ([app.ferry.cast.CapsCheck] against `TvCaps`, long and short side after rotation)
 * says "This video is 4K/8K — too large for this TV stick"; anything else keeps the 2.0 lines. B171: only when the
 * video really is 4K or more (long side > 2560), so a 1440p video on a 1080p stick never reads "4K/8K". Pure Kotlin
 * (`PlayerRulesTest`, fake format and caps).
 */
object PlayerRules {
    enum class Line { TOO_LARGE, FORMAT, OTHER }

    const val FOUR_K_LONG_SIDE = 2560

    /** [decoderProblem] = a decoder init/format error (or a container the extractors don't know: never TOO_LARGE). */
    fun line(
        decoderProblem: Boolean,
        containerProblem: Boolean,
        mime: String?,
        width: Int,
        height: Int,
        rotation: Int,
        caps: app.ferry.core.model.CapsInfo,
    ): Line {
        if (!decoderProblem && !containerProblem) return Line.OTHER
        if (decoderProblem && tooLarge(mime, width, height, rotation, caps)) return Line.TOO_LARGE
        return Line.FORMAT
    }

    fun tooLarge(mime: String?, width: Int, height: Int, rotation: Int, caps: app.ferry.core.model.CapsInfo): Boolean {
        if (maxOf(width, height) <= FOUR_K_LONG_SIDE) return false
        val max = when (mime?.lowercase()) {
            "video/avc" -> caps.avcMax
            "video/hevc" -> caps.hevcMax
            "video/x-vnd.on2.vp9" -> caps.vp9Max
            else -> null
        }
        return app.ferry.cast.CapsCheck.fits(width, height, rotation, max) == false
    }
}
