package app.ferry.core.cast

import app.ferry.core.model.TvStateV2

/**
 * Ph32 (M2, B388, §0.3 mixed versions [PO209]): what the phone may ask of a TV, from its `GET /api/v1/state`.
 * Copy to the TV and "Update Ferry on the TV" need a TV whose state `accepts` them; any other TV (2.1 = api 2, or a
 * 2.2 build before Ph32) gets the honest "update Ferry on the TV first" text instead of a generic error. Pure.
 */
object TvFeatures {
    const val COPY = "copy"
    const val INSTALL = "install"

    /** What this TV build takes (the TV's state `accepts`). */
    val OWN = listOf(COPY, INSTALL)

    fun canCopy(st: TvStateV2?): Boolean = st?.accepts?.contains(COPY) == true

    fun canInstall(st: TvStateV2?): Boolean = st?.accepts?.contains(INSTALL) == true

    /** The phone's answer to "A file for the TV" / "Update Ferry on the TV" for this TV. */
    enum class Answer { Go, OldTv, NoTv }

    fun copyAnswer(st: TvStateV2?): Answer = when {
        st == null -> Answer.NoTv
        canCopy(st) -> Answer.Go
        else -> Answer.OldTv
    }

    fun installAnswer(st: TvStateV2?): Answer = when {
        st == null -> Answer.NoTv
        canInstall(st) -> Answer.Go
        else -> Answer.OldTv
    }

    /**
     * "2.2.339" / "2.3.0-dev.339" / "2.1.185" → (major, minor, run); null when unreadable. A dev build's run is the
     * number after `-dev.` (the CI run), so a dev phone and a dev TV compare by run as release builds do.
     */
    fun parse(v: String?): Triple<Int, Int, Int>? {
        val m = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-dev\.(\d+))?""").find(v?.trim() ?: return null) ?: return null
        val g = m.groupValues
        val run = (g[4].takeIf { it.isNotEmpty() } ?: g[3]).toIntOrNull() ?: return null
        return Triple(g[1].toInt(), g[2].toInt(), run)
    }

    /** True when the TV's Ferry [tvApp] is older than the phone's [phoneApp] (unknown → false: nothing offered). */
    fun tvOlder(tvApp: String?, phoneApp: String): Boolean {
        val t = parse(tvApp) ?: return false
        val p = parse(phoneApp) ?: return false
        return compareValuesBy(t, p, { it.first }, { it.second }, { it.third }) < 0
    }

    /** "Update Ferry on the TV" is shown when the TV answers and its Ferry is older than the phone's (design §6.6). */
    fun offerUpdate(st: TvStateV2?, phoneApp: String): Boolean = st != null && tvOlder(st.app, phoneApp)
}
