package app.ferry.core.device

/**
 * 2.3 (design §1.1, B431): the one way a device name is cleaned in Kotlin, for names typed here and names sent by others.
 * Rules and vectors: `testdata/v2.3/names.json` (the PC's `names.py` reads the same file).
 */
object DeviceName {
    const val MAX = 40

    /** "" = use the default name. */
    fun clean(raw: String?): String {
        if (raw == null) return ""
        val out = StringBuilder(raw.length)
        var gap = false
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            when {
                blank(cp) -> gap = true
                dropped(cp) -> Unit
                else -> {
                    if (gap && out.isNotEmpty()) out.append(' ')
                    gap = false
                    out.appendCodePoint(cp)
                }
            }
        }
        if (out.length <= MAX) return out.toString()
        var end = MAX
        if (Character.isHighSurrogate(out[end - 1])) end--
        while (end > 0 && (out[end - 1] == ' ' || out[end - 1] == '\u200d')) end--
        return out.substring(0, end)
    }

    private fun blank(cp: Int) = cp in 0x09..0x0d || cp == 0x20 || cp == 0x85 || cp == 0xa0 || cp == 0x1680 ||
        cp in 0x2000..0x200a || cp == 0x2028 || cp == 0x2029 || cp == 0x202f || cp == 0x205f || cp == 0x3000

    /** Control characters, direction marks, invisible marks, single halves of a surrogate pair. */
    private fun dropped(cp: Int) = cp < 0x20 || cp in 0x7f..0x9f || cp == 0x061c || cp == 0x200b || cp == 0x200e || cp == 0x200f ||
        cp in 0x202a..0x202e || cp == 0x2060 || cp in 0x2066..0x2069 || cp == 0xfeff || cp in 0xd800..0xdfff
}
