package app.ferry.cast

/**
 * When a phone cast session ends by itself (M17, M25-C4, P14) and when it holds the wake/Wi-Fi locks:
 * idle = the TV is **not playing and** no command (key, seek, next, …) came from the phone for [limitMs]
 * (10 min; the debug extra `CAST_IDLE_MS` shortens it in `CastIdleTest`). On idle the service first sends `stop` to
 * the TV, then ends. Locks are held only while a cast **video** plays (released on pause, M17).
 * Pure Kotlin (`IdleRuleTest`); times are milliseconds from any monotonic clock.
 */
class IdleRule(startMs: Long, val limitMs: Long = LIMIT_MS) {
    private var quietSince = startMs
    private var playing = false

    /** A TV state answer: playing resets the clock (and keeps resetting it while it plays). */
    @Synchronized
    fun onState(playing: Boolean, nowMs: Long) {
        if (playing || this.playing) quietSince = nowMs
        this.playing = playing
    }

    /** Any command the phone sent (controller, notification): the clock starts again. */
    @Synchronized
    fun onCommand(nowMs: Long) {
        quietSince = maxOf(quietSince, nowMs)
    }

    /** true = end the session now (not playing and nothing sent for [limitMs]). */
    @Synchronized
    fun idle(nowMs: Long): Boolean = !playing && nowMs - quietSince >= limitMs

    companion object {
        const val LIMIT_MS = 10 * 60_000L

        /** M17: the wake and Wi-Fi locks only while a cast video plays (the phone's file server feeds it). */
        fun wantLocks(kind: String?, playing: Boolean): Boolean = playing && kind == app.ferry.core.model.CastRequest.VIDEO
    }
}
