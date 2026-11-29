package app.ferry.ui.tv

import kotlin.random.Random

/**
 * Ph17b (T10): the order the slideshow walks the photos in. In order: 0, 1, … n−1, again. Shuffled: rounds of a
 * random order of every photo **except the one on screen**, so the photo on screen plus one round = all n photos,
 * none twice; then a new round after the last one shown. Pure (`SlideshowOrderTest`).
 */
class SlideshowOrder(private val n: Int, private val random: Random = Random.Default) {
    private var round: List<Int> = emptyList()
    private var pos = 0

    /** The photo after [current]: in order, or the next of the shuffled round (a new round when it is used up). */
    fun next(current: Int, shuffle: Boolean): Int {
        if (n <= 1) return 0
        if (!shuffle) return (current + 1) % n
        if (pos >= round.size) newRound(current)
        return round[pos++]
    }

    /** Starts a new shuffled round after [current] (shuffle switched on, or the round is used up). */
    fun newRound(current: Int) {
        if (n <= 1) { round = listOf(0); pos = 0; return }
        round = (0 until n).filter { it != current }.shuffled(random)
        pos = 0
    }
}
