package app.ferry.core.net

/**
 * 2.3 (design §2.3): how long to wait for a hash, for the whole call and for its silence. The other side reads the whole
 * file before it says a word: 30 s and 1 s for every 10 MB. A time-out is asked once more ([ask]).
 */
object HashWait {
    fun ms(size: Long): Long = 30_000 + size / 10_000_000 * 1_000

    suspend fun <T> ask(size: Long, call: suspend (timeoutMs: Long) -> T): T = try {
        call(ms(size))
    } catch (e: FerryException.Timeout) {
        call(ms(size))
    }
}
