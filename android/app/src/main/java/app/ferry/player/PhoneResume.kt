package app.ferry.player

/**
 * 2.3 RF2 (LR4, A2, H220): how the phone's viewer continues a video of another device. Same edges, key and store as the
 * TV's question ([ResumeRule]); the differences: it continues without asking, and a stop within the first 30 s forgets
 * the video instead of storing it, so quick looks don't push real places out of the 200. Pure Kotlin (`PhoneResumeTest`).
 */
object PhoneResume {
    /** How long "Continued from 12:34 · Start over" stays, from the first picture on. */
    const val LINE_MS = 8_000L

    enum class Stop { SAVE, CLEAR, NOTHING }

    /** Where the player starts: the saved place if it is worth continuing, else 0. */
    fun startMs(saved: ResumeRule.Entry?): Long = saved?.takeIf { ResumeRule.offer(it.posMs, it.durMs) }?.posMs ?: 0

    /**
     * What a stop (pause, swipe, close, screen off, every 10 s) does with the saved place. [reached] = this video has
     * shown its picture since it was loaded; before that the player's position says nothing about what was watched, and
     * an [idle] player (error, nothing loaded) keeps the last good place too.
     */
    fun onStop(reached: Boolean, idle: Boolean, ended: Boolean, posMs: Long, durMs: Long): Stop = when {
        !reached || idle -> Stop.NOTHING
        !ResumeRule.keepAfterStop(ended, posMs, durMs) || posMs <= ResumeRule.EDGE_MS -> Stop.CLEAR
        else -> Stop.SAVE
    }
}
