package app.ferry.core.cast

import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2

/**
 * State v3 (design §5.3; plan §2.3): [TvStateV2] with the optional v3 fields (`foreground`, `overlay`, `speed`,
 * `loop`, `frame_ms`, `zoom.min/max/kind`, `path`, `book`, `playlist`). One class reads a 2.0, 2.1 and 2.2 TV alike
 * (every field has a default; a missing `api` = 1), so there is no second state type to keep in step.
 */
typealias TvStateV3 = TvStateV2

/**
 * TV control API v3 (design §5.3, §5.2.4, M210/M219; plan §2.3/§2.4): the new actions, their field rules and the
 * new `ignored` reasons. Pure; the TV server asks [problem] for the v3 actions (400 + reason when not null), the
 * phone uses [API] to know when it may send them (older TVs answer 400 to every one of them).
 */
object ControlV3 {
    /** `GET /api/v1/state` `api` of a TV that understands these actions. */
    const val API = 3

    // Actions. `zoom` and `volume` keep their 2.1 names: a body with `level` is the v3 (absolute) form.
    const val SCRUB = "scrub"
    const val FRAME = "frame"
    const val SPEED = "speed"
    const val LOOP = "loop"
    /** Bring Ferry to the front (R25, M201; handled from Ph29c). */
    const val FRONT = "front"
    /** Ph32 (M2, B388): Ferry's own update from the phone: `items` = one `.apk` the TV downloads, checks, installs. */
    const val INSTALL = "install"
    val NEW_ACTIONS = setOf(SCRUB, FRAME, SPEED, LOOP, FRONT, INSTALL)

    const val PHASE_START = "start"
    const val PHASE_MOVE = "move"
    const val PHASE_END = "end"
    val PHASES = setOf(PHASE_START, PHASE_MOVE, PHASE_END)

    const val LOOP_SET_A = "set_a"
    const val LOOP_SET_B = "set_b"
    const val LOOP_CLEAR = "clear"
    val LOOP_OPS = setOf(LOOP_SET_A, LOOP_SET_B, LOOP_CLEAR)

    /** R23: the speeds the TV takes (the phone's sheet offers exactly these). */
    val SPEEDS = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0)

    /** Absolute zoom: views 1–4×, books (text size) 0.8–2.0; the request range is their union, the TV clamps per kind. */
    const val ZOOM_VIEW_MIN = 1.0
    const val ZOOM_VIEW_MAX = 4.0
    const val ZOOM_TEXT_MIN = 0.8
    const val ZOOM_TEXT_MAX = 2.0
    const val ZOOM_KIND_VIEW = "view"
    const val ZOOM_KIND_TEXT = "text"

    /** Absolute volume: a whole number 0..max; the TV clamps to its own max. Larger than any stick's steps. */
    const val VOLUME_LEVEL_MAX = 100

    /** R24: the shortest loop (B − A); shorter → `ignored:loop_too_short`. */
    const val LOOP_MIN_MS = 1_000L

    // New `ignored` reasons (409), next to ControlResult's 2.1 ones.
    const val PASSTHROUGH = "passthrough"
    const val LOOP_TOO_SHORT = "loop_too_short"
    const val NOT_IN_FRONT = "not_in_front"

    /** True when [c] uses the v3 form (a new action, or `zoom`/`volume` with `level`). */
    fun isV3(c: ControlRequest): Boolean =
        c.action in NEW_ACTIONS ||
            ((c.action == ControlRequest.ZOOM || c.action == ControlRequest.VOLUME) && c.level != null)

    /** For a v3 request ([isV3]): null = valid, else the reason for the 400. Not for 2.1-form requests. */
    fun problem(c: ControlRequest): String? = when (c.action) {
        ControlRequest.ZOOM -> zoomProblem(c)
        ControlRequest.VOLUME -> volumeProblem(c)
        SCRUB -> when {
            c.phase == null || c.phase !in PHASES -> "scrub needs phase start|move|end"
            c.positionMs == null || c.positionMs < 0 -> "scrub needs position_ms >= 0"
            else -> null
        }
        FRAME -> if (c.dir == -1 || c.dir == 1) null else "frame needs dir -1|1"
        SPEED -> if (c.value != null && SPEEDS.any { it == c.value }) null else "speed needs value 0.5|0.75|1|1.25|1.5|2"
        LOOP -> loopProblem(c)
        FRONT -> null
        INSTALL -> {
            val it = c.items
            when {
                it == null || it.size != 1 -> "install needs one item"
                !it[0].url.startsWith("http://") -> "install needs an http url"
                !it[0].name.endsWith(".apk", ignoreCase = true) -> "install needs an .apk"
                else -> null
            }
        }
        else -> "unknown action"
    }

    private fun zoomProblem(c: ControlRequest): String? {
        val level = c.level ?: return "zoom needs level"
        if (c.zoom != null) return "zoom: level or zoom, not both"
        if (level.isNaN() || level < ZOOM_TEXT_MIN || level > ZOOM_VIEW_MAX) return "zoom level out of 0.8..4"
        val inRange = listOfNotNull(c.panDx, c.panDy).all { it in -1.0..1.0 }
        return if (inRange) null else "pan out of -1..1"
    }

    private fun volumeProblem(c: ControlRequest): String? {
        val level = c.level ?: return "volume needs level"
        if (c.volume != null) return "volume: level or volume, not both"
        val whole = !level.isNaN() && level == Math.floor(level)
        return if (whole && level >= 0 && level <= VOLUME_LEVEL_MAX) null else "volume level must be a whole number 0..100"
    }

    private fun loopProblem(c: ControlRequest): String? {
        val marks = c.aMs != null || c.bMs != null
        if (c.op != null && marks) return "loop: op or a_ms/b_ms, not both"
        if (c.op != null) return if (c.op in LOOP_OPS) null else "loop needs op set_a|set_b|clear"
        if (c.aMs == null || c.bMs == null) return "loop needs op or a_ms and b_ms"
        return if (c.aMs >= 0 && c.bMs >= 0) null else "loop marks must be >= 0"
    }

    /** R24 (TV side): marks [aMs]..[bMs] make a loop the TV keeps (else `ignored:loop_too_short`). */
    fun loopLongEnough(aMs: Long, bMs: Long): Boolean = bMs - aMs >= LOOP_MIN_MS
}
