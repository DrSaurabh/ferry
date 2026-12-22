package app.ferry.core.epub

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/** One entry as the zip's central directory declares it ([compressedSize] / [size] may be -1 = unknown). */
data class ZipEntryInfo(val name: String, val size: Long, val compressedSize: Long)

/** A zip limit was crossed (declared or while inflating): the book or the page is refused. */
class ZipLimitException(message: String) : IOException(message)

/**
 * Ph30 (design §5.5, M218(3)): zip-bomb limits of a book. [check] looks at the declared entry list (≤ 10 000
 * entries, ≤ 300 MB in all, ≤ 50 MB and ≤ 100:1 per entry); [counting] serves one entry through a stream that counts
 * the **inflated** bytes and stops at `min(declared size, 50 MB)` — a header that understates the size fails the read
 * — while [Budget] stops one opening / one chapter at 300 MB. Pure Kotlin (`ZipLimitsTest`).
 */
data class ZipLimits(
    val maxEntries: Int = 10_000,
    val maxTotal: Long = 300L * 1024 * 1024,
    val maxEntry: Long = 50L * 1024 * 1024,
    val maxRatio: Long = 100,
) {
    /** null = within the limits, else the reason (for the log). */
    fun check(entries: List<ZipEntryInfo>): String? {
        if (entries.size > maxEntries) return "entries"
        var total = 0L
        for (e in entries) {
            if (e.size < 0) return "unknown_size"
            if (e.size > maxEntry) return "entry_size"
            if (e.size > maxRatio * maxOf(e.compressedSize, 1L) && e.size > 64 * 1024) return "ratio" // small files may compress well
            total += e.size
            if (total > maxTotal) return "total"
        }
        return null
    }

    /** The inflated bytes of the whole book, shared by every [counting] stream of one open book. */
    class Budget(val max: Long) {
        private val used = AtomicLong()
        val usedBytes: Long get() = used.get()
        fun take(n: Long) {
            if (used.addAndGet(n) > max) throw ZipLimitException("book total over $max bytes")
        }
    }

    fun budget() = Budget(maxTotal)

    /** [inp] (the entry's inflating stream) limited to `min(declared, maxEntry)` bytes and to [budget]. */
    fun counting(inp: InputStream, declared: Long, budget: Budget): InputStream =
        CountingStream(inp, if (declared < 0) maxEntry else minOf(declared, maxEntry), budget)

    private class CountingStream(inp: InputStream, private val cap: Long, private val budget: Budget) : FilterInputStream(inp) {
        private var count = 0L

        private fun counted(n: Int): Int {
            if (n > 0) {
                count += n
                if (count > cap) throw ZipLimitException("entry larger than declared ($cap bytes)")
                budget.take(n.toLong())
            }
            return n
        }

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) counted(1)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int = counted(super.read(b, off, len))

        override fun skip(n: Long): Long {
            val buf = ByteArray(8192)
            var left = n
            while (left > 0) {
                val r = read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (r < 0) break
                left -= r
            }
            return n - left
        }
    }

    /** Reads all of [inp] (already [counting]) into memory. */
    fun readAll(inp: InputStream): ByteArray = inp.use { it.readBytes() }
}
