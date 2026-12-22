package app.ferry.core.cast

/**
 * M210 (R22): where a frame step lands. The TV feeds the presentation time of each rendered frame ([onFrame], from
 * `ExoPlayer.setVideoFrameMetadataListener`; the last [KEEP] values in a fixed ring, nothing allocated per frame).
 * Interval = median of the deltas (fallback: the format's frame rate, then 33 ms). A step seeks with
 * `SeekParameters.EXACT` to the **middle** between two frames so that EXACT lands on the neighbour: ExoPlayer shows the
 * first frame with PTS ≥ target (B356), so forward `pts + 0.5 × interval`, back `pts − 1.5 × interval` (M210's
 * `+1.5 / −0.5` is kept for a player that shows the last frame ≤ target); no step repeats or skips a frame.
 * Not thread-safe: use it on the player's (main) thread.
 */
class FrameStep(
    /**
     * B356: what an EXACT seek shows. ExoPlayer skips the decoded frames before the seek position, so it shows the
     * **first frame with PTS ≥ target** (true, the default); M210 assumed the last frame ≤ target (false). Either way
     * the target is the middle between two frames, so rounded or uneven timestamps cannot skip or repeat a frame.
     */
    private val atOrAfter: Boolean = true,
    private val formatFps: () -> Float? = { null },
) {
    private val ptsUs = LongArray(KEEP)
    private var count = 0
    private var next = 0
    private val deltas = LongArray(KEEP - 1)

    private var knownUs = 0L

    /**
     * One rendered frame's presentation time (µs). A value not after the last one (a back step or seek) restarts the
     * list; the interval measured so far is kept for the next step.
     */
    fun onFrame(presentationTimeUs: Long) {
        if (count > 0 && presentationTimeUs <= ptsUs[(next + KEEP - 1) % KEEP]) restart()
        ptsUs[next] = presentationTimeUs
        next = (next + 1) % KEEP
        if (count < KEEP) count++
    }

    private fun formatUs(): Long? = formatFps()?.takeIf { it > 0f && it.isFinite() }?.let { (1_000_000.0 / it).toLong() }

    private fun restart() {
        count = 0
        next = 0
    }

    /** R206: a seek that is not a frame step: the next frame starts a new list; the interval measured so far is kept. */
    fun jumped() {
        intervalUs()
        restart()
    }

    /** New media: forget the PTS list and the measured interval. */
    fun reset() {
        restart()
        knownUs = 0
    }

    /** The last rendered frame's PTS in µs, or null before the first frame. */
    fun lastPtsUs(): Long? = if (count == 0) null else ptsUs[(next + KEEP - 1) % KEEP]

    /**
     * Frame interval in µs: median of the recorded deltas (≥ 2 frames; remembered across back steps), else the
     * format's fps, else 33 ms.
     */
    fun intervalUs(): Long {
        if (count >= 2) {
            val start = (next + KEEP - count) % KEEP
            val n = count - 1
            val most = maxOf(MAX_GAP_US, formatUs()?.let { it * 5 / 2 } ?: 0L)
            var m = 0
            for (i in 0 until n) {
                val d = ptsUs[(start + i + 1) % KEEP] - ptsUs[(start + i) % KEEP]
                if (d <= most) deltas[m++] = d // B7 (CO209): a longer gap is a jump (a seek while paused), not a frame
            }
            java.util.Arrays.sort(deltas, 0, m)
            val median = if (m == 0) 0L else if (m % 2 == 1) deltas[m / 2] else (deltas[m / 2 - 1] + deltas[m / 2]) / 2
            if (median > 0) {
                knownUs = median
                return median
            }
        }
        if (knownUs > 0) return knownUs
        return formatUs() ?: FALLBACK_US
    }

    /** `frame_ms` for the state (R22). */
    fun frameMs(): Long = (intervalUs() + 500) / 1_000

    /** Seek target in **µs** for one step in [dir] (−1/1) from [positionUs] (the last frame's PTS when known). */
    fun targetUs(dir: Int, positionUs: Long): Long {
        val pts = lastPtsUs() ?: positionUs
        val i = intervalUs()
        val t = when {
            atOrAfter -> if (dir > 0) pts + i / 2 else pts - i * 3 / 2
            else -> if (dir > 0) pts + i * 3 / 2 else pts - i / 2
        }
        return t.coerceAtLeast(0)
    }

    companion object {
        const val KEEP = 12
        /** B7 (CO209): the longest gap that can be one frame (4 fps), unless the format says it is slower. */
        const val MAX_GAP_US = 250_000L
        const val FALLBACK_US = 33_000L
    }
}

/** R23 / M219(4): speed values and how the TV shows them. */
object SpeedRules {
    /** The badge / chip text: "1.5×", "0.75×", "2×". */
    fun label(value: Double): String {
        val s = if (value == Math.floor(value)) value.toLong().toString() else value.toString().trimEnd('0')
        return "$s×"
    }

    /** The permanent corner chip shows only while the speed is not 1×. */
    fun showChip(value: Double): Boolean = value != 1.0

    /** The Menu row's ←/→: the next value in [ControlV3.SPEEDS] (stays at the ends). */
    fun step(current: Double, dir: Int): Double {
        val list = ControlV3.SPEEDS
        val i = list.indexOfFirst { it == current }.let { if (it < 0) list.indexOf(1.0) else it }
        return list[(i + dir).coerceIn(0, list.lastIndex)]
    }

    /**
     * After setting [requested] the TV reads the player's speed back ([applied]); not applied (passthrough audio)
     * → `ignored:passthrough` and the speed stays 1× (M219(4)).
     */
    fun result(requested: Double, applied: Double): String? =
        if (kotlin.math.abs(applied - requested) < 0.001) null else ControlV3.PASSTHROUGH
}

/**
 * R24: the A–B loop marks on the TV. Pure; the player wires B to a `PlayerMessage` and A to its `seekTo`.
 * Cleared by Clear, new media, or a user seek outside [A, B]. Counts its jumps for `loop jumps=`.
 */
class LoopRules {
    var a: Long? = null
        private set
    var b: Long? = null
        private set
    var jumps = 0
        private set

    /** The active loop (both marks, B − A ≥ 1 s), else null. */
    val active: Pair<Long, Long>? get() {
        val a = a ?: return null
        val b = b ?: return null
        return if (ControlV3.loopLongEnough(a, b)) a to b else null
    }

    /** `loop {op}` at [positionMs]: null = applied, else the `ignored` reason. */
    fun op(op: String, positionMs: Long): String? = when (op) {
        ControlV3.LOOP_SET_A -> {
            val b = b
            if (b != null && !ControlV3.loopLongEnough(positionMs, b)) ControlV3.LOOP_TOO_SHORT
            else { a = positionMs; null }
        }
        ControlV3.LOOP_SET_B -> {
            val a = a
            if (a != null && !ControlV3.loopLongEnough(a, positionMs)) ControlV3.LOOP_TOO_SHORT
            else { b = positionMs; null }
        }
        else -> { clear(); null }
    }

    /** `loop {a_ms, b_ms}` (dragged flags): both at once, or `loop_too_short`. */
    fun marks(aMs: Long, bMs: Long): String? {
        if (!ControlV3.loopLongEnough(aMs, bMs)) return ControlV3.LOOP_TOO_SHORT
        a = aMs
        b = bMs
        return null
    }

    /** The player reached B: where to jump (A), counted. Null when no active loop. */
    fun onReachedB(): Long? = active?.first?.also { jumps++ }

    /** A seek the user asked for: outside [A, B] clears the loop (returns true when it did). */
    fun onUserSeek(toMs: Long): Boolean {
        val (a, b) = active ?: return false
        if (toMs in a..b) return false
        clear()
        return true
    }

    fun clear() {
        a = null
        b = null
    }

    /** New media: clear and restart the jump count. */
    fun reset() {
        clear()
        jumps = 0
    }
}

/** R24 [PS220b]: the loop marks on the TV's seek bar (drawn as the bar's extra markers) and where they sit. */
object LoopMarks {
    /** The mark times to draw: A and/or B, whichever is set, in order. */
    fun times(a: Long?, b: Long?): LongArray = listOfNotNull(a, b).sorted().toLongArray()

    /** Where a mark at [timeMs] sits on a bar of [durationMs], 0..1 (unknown duration → 0). */
    fun fraction(timeMs: Long, durationMs: Long): Float =
        if (durationMs <= 0) 0f else (timeMs.toDouble() / durationMs).coerceIn(0.0, 1.0).toFloat()
}
