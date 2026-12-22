package app.ferry.core.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** M243 (Ph29c): the standby listener at boot and with the switch; the TV's `front` answer (design §5.4). */
class BootRuleTest {
    @Test fun bootStartsOnlyOnAnOpenedTvWithTheSwitchOn() {
        assertTrue(FrontRules.startOnBoot(realTv = true, openedOnce = true, switchOn = true))
        assertFalse("never opened on this TV", FrontRules.startOnBoot(realTv = true, openedOnce = false, switchOn = true))
        assertFalse("switch off", FrontRules.startOnBoot(realTv = true, openedOnce = true, switchOn = false))
        assertFalse("a phone never runs it", FrontRules.startOnBoot(realTv = false, openedOnce = true, switchOn = true))
    }

    @Test fun standbyNeedsARealTvAndTheSwitch() {
        assertTrue(FrontRules.standby(realTv = true, switchOn = true))
        assertFalse(FrontRules.standby(realTv = true, switchOn = false))
        assertFalse(FrontRules.standby(realTv = false, switchOn = true))
    }

    @Test fun frontAnswer() {
        assertEquals("ok", FrontRules.result(resumed = true, api = 30))
        assertEquals("blocked", FrontRules.result(resumed = false, api = 30))
        assertEquals(1_500L, FrontRules.CHECK_MS)
    }
}
