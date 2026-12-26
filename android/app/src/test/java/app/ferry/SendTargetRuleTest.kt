package app.ferry

import app.ferry.core.FerryJson
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.ui.phone.send.SendTargetRule
import app.ferry.ui.phone.send.SendTargetRule.Back
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3 Ph50 (design §1.5, H223): which devices the sheet offers, which one has the tick, and how long a phone or TV stays the target. */
class SendTargetRuleTest {
    private fun d(id: Char, name: String, type: String, host: String, vararg caps: String) = Device(DeviceKey("$id".repeat(16), name), type, host, 8765, "2.3.1", caps.toList())
    private val pc = d('a', "Home PC", Device.PC, "192.168.1.5", "fs", "dest")
    private val study = d('b', "Study PC", Device.PC, "192.168.1.6")
    private val mia = d('c', "Mia's phone", Device.PHONE, "192.168.1.7", "fs", "upload")
    private val tv = d('d', "Living room TV", Device.TV, "192.168.1.8", "fs", "upload")
    private val tv22 = Device(DeviceKey(null, "Bedroom TV"), Device.TV, "192.168.1.9", 8766, "2.2.371", emptyList()) // `info` answers 404

    @Test fun everyDeviceThatCanReceiveOnce() {
        val looksOnly = d('e', "Old phone", Device.PHONE, "192.168.1.10", "fs")
        val rows = SendTargetRule.rows(listOf(mia, looksOnly, study, pc, tv, tv22), pc)
        assertEquals("the PC in use first, the others stay where they are", listOf(pc, mia, study, tv, tv22), rows)
        assertEquals(listOf(mia, study, pc), SendTargetRule.rows(listOf(mia, study, pc), null))
        assertEquals("known before the first search", listOf(pc), SendTargetRule.rows(emptyList(), pc))
    }

    /** B7: one device is ticked, never two. */
    @Test fun oneDeviceIsTicked() {
        val rows = SendTargetRule.rows(listOf(mia, study, tv, tv22), pc)
        assertEquals(0, SendTargetRule.ticked(rows, pc.key))
        assertEquals(1, SendTargetRule.ticked(rows, mia.key))
        assertEquals("renamed meanwhile", 1, SendTargetRule.ticked(rows, mia.key.copy(name = "Phone")))
        assertEquals("a 2.2 TV by its name", 4, SendTargetRule.ticked(rows, tv22.key))
        assertEquals("gone", -1, SendTargetRule.ticked(rows, DeviceKey("f".repeat(16), "Mia's phone")))
        assertEquals("no PC yet", -1, SendTargetRule.ticked(rows, null))
    }

    /** Design §2.4: a TV that still has 2.2 is offered, and gets 2.2's copy behind the same button. */
    @Test fun aTvWith22IsOfferedAndGetsCopies() {
        assertTrue(tv22.canReceive && tv22.byCopy)
        assertFalse(tv.byCopy)
        assertFalse(mia.byCopy)
        assertEquals("kept while the system's file chooser is open", tv22, FerryJson.decodeFromString(Device.serializer(), FerryJson.encodeToString(Device.serializer(), tv22)))
    }

    @Test fun equalNamesAreToldApart() {
        val twin = d('e', "Mia's phone", Device.PHONE, "192.168.1.70", "upload")
        assertEquals(listOf("Home PC", "Mia's phone · .7", "Mia's phone · .70"), SendTargetRule.names(listOf(pc, mia, twin)))
    }

    @Test fun aPhoneIsTheTargetForThisUseOnly() {
        val min = 60_000L
        assertEquals(Back.Keep, SendTargetRule.back(0, picking = false))
        assertEquals("30 minutes are still this use", Back.Keep, SendTargetRule.back(30 * min, picking = false))
        assertEquals(Back.ThePc, SendTargetRule.back(30 * min + 1, picking = false))
        assertEquals("never while photos are picked", Back.ThePcAfterThePicks, SendTargetRule.back(300 * min, picking = true))
        assertEquals(Back.Keep, SendTargetRule.back(5 * min, picking = true))
    }

    /** The share sheet of other apps has no chip: it never asks what the Send tab has chosen. */
    @Test fun sharesFromOtherAppsNeverAskTheSendTab() {
        val users = RepoFiles.kotlinFiles("android/app/src/main/java").filter { f -> f.readLines().any { "SendToViewModel" in it && !it.trimStart().startsWith("*") } }.map { it.name }.toSet()
        assertEquals(setOf("SendTo.kt", "SendToSheet.kt", "SendScreen.kt", "PhoneRoot.kt"), users)
        assertTrue(RepoFiles.kotlinFiles("android/app/src/main/java").first { it.name == "ShareReceiverActivity.kt" }.readText().let { "rememberSendFlow(" in it && "to =" !in it })
    }
}
