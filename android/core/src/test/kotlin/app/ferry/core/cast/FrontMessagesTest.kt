package app.ferry.core.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Design §5.4 / §5.2.1, M242 (Ph29c): which bring-to-front message the phone shows. */
class FrontMessagesTest {
    @Test fun bannerOnlyWhenTheTvSaysNotInFront() {
        assertEquals(FrontNote.None, FrontMessages.banner(foreground = true, blockedBefore = false))
        assertEquals("an older TV has no foreground field", FrontNote.None, FrontMessages.banner(null, false))
        assertEquals(FrontNote.Banner, FrontMessages.banner(foreground = false, blockedBefore = false))
        assertEquals(FrontNote.BlockedBanner, FrontMessages.banner(foreground = false, blockedBefore = true))
    }

    @Test fun afterAFrontAttempt() {
        assertEquals(FrontNote.None, FrontMessages.after("ok", blockedBefore = false))
        assertEquals(FrontNote.None, FrontMessages.after("ok", blockedBefore = true))
        assertEquals("the remote steps once per TV", FrontNote.BlockedOnce, FrontMessages.after("blocked", blockedBefore = false))
        assertEquals(FrontNote.BlockedBanner, FrontMessages.after("blocked", blockedBefore = true))
        assertEquals(FrontNote.NoAnswer, FrontMessages.after("no_answer", blockedBefore = false))
    }

    /** B7 (CO210): a slow start is not a TV that blocks: longer wait, own answer, the button stays. */
    @Test fun slowIsNotBlocked() {
        assertEquals("ok", FrontRules.result(resumed = true, api = 28))
        assertEquals("slow", FrontRules.result(resumed = false, api = 28))
        assertEquals("blocked", FrontRules.result(resumed = false, api = 30))
        assertEquals(FrontRules.ALLOWED_CHECK_MS, FrontRules.checkMs(api = 25, overlay = false))
        assertEquals(FrontRules.ALLOWED_CHECK_MS, FrontRules.checkMs(api = 30, overlay = true))
        assertEquals(FrontRules.CHECK_MS, FrontRules.checkMs(api = 30, overlay = false))
        assertEquals(FrontNote.None, FrontMessages.after("slow", blockedBefore = false))
    }

    @Test fun autoTryOncePerAppStartOnlyForABlockingTv() {
        assertTrue(FrontMessages.autoTry(blockedBefore = true, triedThisStart = false))
        assertFalse(FrontMessages.autoTry(blockedBefore = true, triedThisStart = true))
        assertFalse(FrontMessages.autoTry(blockedBefore = false, triedThisStart = false))
    }
}
