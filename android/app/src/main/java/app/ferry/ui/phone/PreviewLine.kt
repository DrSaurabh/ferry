package app.ferry.ui.phone

/** The preview's info line (2.1 M24, 2.2 M236c): sizes, length, resolution class, no codec names. Pure (`ZoomMathTest`). */
object PreviewLine {
    /** By the short side, so portrait videos get the same class: 8K, 4K, 1440p, 1080p, 720p, else "<short>p". */
    fun resolution(w: Int, h: Int): String? {
        if (w <= 0 || h <= 0) return null
        val s = minOf(w, h)
        return when {
            s >= 4320 -> "8K"
            s >= 2160 -> "4K"
            s >= 1440 -> "1440p"
            s >= 1080 -> "1080p"
            s >= 720 -> "720p"
            else -> "${s}p"
        }
    }

    fun length(ms: Long): String? {
        if (ms <= 0) return null
        val t = (ms + 500) / 1000
        val h = t / 3600
        val m = (t % 3600) / 60
        val sec = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /**
     * 2.2 info line (M236c): videos "3840×2160 · 0:42 · 4K"; photos "4000×3000 · 3.1 MB · Today 18:04" ([size] and
     * [taken] are the caller's formatted texts; empty parts are left out).
     */
    fun of(w: Int, h: Int, durationMs: Long, isVideo: Boolean, size: String? = null, taken: String? = null): String {
        val dims = if (w > 0 && h > 0) "$w×$h" else null
        val parts = if (isVideo) listOf(dims, length(durationMs), resolution(w, h)) else listOf(dims, size, taken)
        return parts.filterNot { it.isNullOrEmpty() }.joinToString(" · ")
    }
}
