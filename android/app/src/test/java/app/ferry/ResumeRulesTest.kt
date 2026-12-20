package app.ferry

import app.ferry.player.ResumeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ph28b (B14, design §5.6 [H132], plan B14 row): play / toggle answer "Resume?"; the position is kept on every stop
 * unless the video ended or ≥ 95 % was watched; the Continue row (B319) lists offerable saves with their item,
 * newest first.
 */
class ResumeRulesTest {
    @Test
    fun playAndToggleAnswerResume() {
        assertTrue(ResumeRule.answersResume("toggle"))
        assertTrue(ResumeRule.answersResume("play"))
        assertFalse(ResumeRule.answersResume("pause"))
        assertFalse(ResumeRule.answersResume("seek"))
        assertFalse(ResumeRule.answersResume("next"))
    }

    @Test
    fun savedOnEveryStopClearedAt95Percent() {
        val dur = 600_000L
        assertTrue(ResumeRule.keepAfterStop(ended = false, posMs = 45_000, durMs = dur)) // pause, Back, next, stop, error
        assertTrue(ResumeRule.keepAfterStop(false, 569_999, dur)) // 94.99 %
        assertFalse(ResumeRule.keepAfterStop(false, 570_000, dur)) // 95 %: watched
        assertFalse(ResumeRule.keepAfterStop(true, 100_000, dur)) // ended
        assertTrue(ResumeRule.keepAfterStop(false, 900_000, -1)) // duration unknown: never "watched"
        assertTrue(ResumeRule.watched(95, 100))
        assertFalse(ResumeRule.watched(94, 100))
        assertFalse(ResumeRule.watched(0, 0))
        assertEquals(10_000L, ResumeRule.TICK_MS)
    }

    @Test
    fun itemKeepsNameAndPathOnThePc() {
        assertEquals("/api/v1/outbox/3/big%20one.mp4", ResumeRule.pathOf("http://192.0.2.5:8765/api/v1/outbox/3/big%20one.mp4"))
        assertEquals("/api/v2/fs/file?root=r&path=a%2Fb.mp4", ResumeRule.pathOf("http://pc:8765/api/v2/fs/file?root=r&path=a%2Fb.mp4"))
        assertEquals("/x", ResumeRule.pathOf("/x"))
        val i = ResumeRule.Item("Holiday; part 1.mp4", "/api/v1/outbox/3/x.mp4")
        assertEquals(i, ResumeRule.decodeItem(ResumeRule.encodeItem(i)))
        assertNull(ResumeRule.decodeItem(null))
        assertNull(ResumeRule.decodeItem("no-newline"))
        assertNull(ResumeRule.decodeItem("relative\nname"))
        assertNull(ResumeRule.decodeItem("/p\n"))
    }

    @Test
    fun continueRowNewestFirstOnlyOfferableWithItem() {
        val saved = mapOf(
            "a" to ResumeRule.Entry(45_000, 600_000, 100),
            "b" to ResumeRule.Entry(60_000, 600_000, 300),
            "c" to ResumeRule.Entry(10_000, 600_000, 400), // < 30 s in: no question, not in the row
            "d" to ResumeRule.Entry(50_000, 600_000, 200), // no item (saved by an older version)
            "e" to ResumeRule.Entry(590_000, 600_000, 500), // < 30 s before the end
        )
        assertEquals(listOf("b", "a"), ResumeRule.continueKeys(saved, setOf("a", "b", "c", "e")))
        assertEquals(listOf("b"), ResumeRule.continueKeys(saved, setOf("a", "b"), max = 1))
        assertEquals(emptyList<String>(), ResumeRule.continueKeys(emptyMap(), emptySet()))
    }
}
