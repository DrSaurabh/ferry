package app.ferry.ui.phone

/** The preview's top line (M24): "4K · 0:42" — resolution class + length, no codec names. Pure (`ZoomMathTest`). */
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

    /** Videos "4K · 0:42"; photos "4000 × 3000". */
    fun of(w: Int, h: Int, durationMs: Long, isVideo: Boolean): String =
        if (isVideo) listOfNotNull(resolution(w, h), length(durationMs)).joinToString(" · ")
        else if (w > 0 && h > 0) "$w × $h" else ""
}
