package app.ferry

import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.ui.tv.TvLookRule
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2.3 Ph54 (design §1.2, §4.2, §4.3): the order of the TV's device cards, and who a file can be sent to. */
class TvLookRuleTest {
    private fun dev(n: Int, type: String, vararg caps: String) = Device(DeviceKey("%016x".format(n), "D$n"), type, "10.0.0.$n", 8765, "2.3.0", caps.toList())
    private val pc = dev(1, Device.PC, "fs")
    private val pc2 = dev(2, Device.PC, "fs")
    private val phone = dev(3, Device.PHONE, "fs", "upload")
    private val phone2 = dev(4, Device.PHONE, "fs", "upload")
    private val tv = dev(5, Device.TV, "fs", "upload")
    private val tv22 = dev(6, Device.TV)
    private val pc21 = dev(7, Device.PC, "receive")

    private fun keys(l: List<Device>) = l.map { it.key.key }

    @Test fun thePcInUseThenPcsPhonesTvs() {
        assertEquals(listOf(pc, pc2, phone, tv), TvLookRule.rows(listOf(tv, phone, tv22, pc2, pc21, pc), pc, emptyList()))
        assertEquals("without a PC", listOf(phone, tv), TvLookRule.rows(listOf(tv, phone), null, emptyList()))
    }

    @Test fun aNewCardIsTheLastOne() {
        val before = TvLookRule.rows(listOf(tv, phone), pc, emptyList())
        val now = TvLookRule.rows(listOf(tv, phone, phone2, pc2), pc, keys(before))
        assertEquals(before + listOf(pc2, phone2), now)
        assertEquals("one that went away and came back, too", listOf(pc, tv, phone), TvLookRule.rows(listOf(phone, tv), pc, keys(listOf(pc, tv))))
    }

    @Test fun aFileGoesToWhoeverCanTakeIt() {
        assertEquals("a 2.1 PC takes files, a 2.2 TV only a phone's copy", listOf(pc, pc2, pc21, phone, tv),
            TvLookRule.targets(listOf(tv22, tv, phone, pc2, pc21), pc, emptyList()))
    }
}
