package app.ferry.core.fs

import app.ferry.core.device.DeviceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** 2.2 Ph27b (X3 default = last used per PC, M3 per-phone folder, M234 prefill): [SendDest]. */
class DestPrefsTest {
    private val photos = FsLoc("T", listOf("Photos", "2024"))

    @Test
    fun defaultIsInboxAndMemoryIsPerPc() {
        assertEquals(SendDest.INBOX, SendDest.remembered(null, "PC-A"))
        assertEquals(SendDest.INBOX, SendDest.remembered("not json", "PC-A"))
        var s = SendDest.remember(null, "PC-A", photos)
        assertEquals(photos, SendDest.remembered(s, "PC-A"))
        assertEquals(SendDest.INBOX, SendDest.remembered(s, "PC-B"))
        assertEquals(SendDest.INBOX, SendDest.remembered(s, null as String?))
        s = SendDest.remember(s, "PC-B", FsLoc("outbox"))
        s = SendDest.remember(s, "PC-A", FsLoc("T", listOf("Send here")))
        assertEquals(FsLoc("T", listOf("Send here")), SendDest.remembered(s, "PC-A"))
        assertEquals(FsLoc("outbox"), SendDest.remembered(s, "PC-B"))
    }

    @Test
    fun oldestPcDroppedPastLimit() {
        var s: String? = null
        for (i in 0..SendDest.MAX_PCS) s = SendDest.remember(s, "PC-$i", photos)
        val m = SendDest.decode(s)
        assertEquals(SendDest.MAX_PCS, m.size)
        assertFalse(m.containsKey("PC-0"))
        assertTrue(m.containsKey("PC-${SendDest.MAX_PCS}"))
    }

    @Test
    fun targetRules() {
        // 2.1 PC (no `dest`): always the inbox request (no root), whatever was chosen (M223).
        assertNull(SendDest.target(photos, pcTakesDest = false, perPhone = true, phoneName = "Pixel"))
        assertNull(SendDest.target(SendDest.INBOX, pcTakesDest = true, perPhone = false, phoneName = "Pixel"))
        assertEquals(photos, SendDest.target(photos, pcTakesDest = true, perPhone = false, phoneName = "Pixel"))
        // M3: the per-phone folder applies only to the inbox.
        assertEquals(FsLoc("inbox", listOf("Pixel")), SendDest.target(SendDest.INBOX, true, true, "Pixel"))
        assertEquals(photos, SendDest.target(photos, true, true, "Pixel"))
        assertNull(SendDest.target(SendDest.INBOX, true, true, " "))
    }

    @Test
    fun chipAndPrefill() {
        assertEquals("Home-PC › 2024", SendDest.chipText("Home-PC", photos, "Test disk (T:)"))
        assertEquals("Home-PC › Ferry inbox", SendDest.chipText("Home-PC", SendDest.INBOX, "Ferry inbox"))
        val utc = TimeZone.getTimeZone("UTC")
        val dec3 = 1_796_256_000_000L // 2026-12-03T00:00:00Z
        assertEquals("3 Dec 2026", SendDest.newFolderName(dec3, 0L, utc))
        assertEquals("3 Dec 2026", SendDest.newFolderName(null, dec3 + 3_600_000L, utc))
        assertEquals("1 Jan 1970", SendDest.newFolderName(null, 0L, utc))
    }

    /** 2.3 Ph49b (design §1.4): by the PC's id; what 2.2 kept by the name moves with the first answer. */
    @Test
    fun theFolderMovesFromTheNameToTheId() {
        val home = DeviceKey("aaaaaaaaaaaaaaaa", "Home PC")
        val twin = DeviceKey("bbbbbbbbbbbbbbbb", "Home PC")
        val of22 = SendDest.remember(SendDest.remember(null, "OFFICE", FsLoc("D")), "Home  PC", photos) // 2.2 kept the raw name
        assertEquals("before it has moved", photos, SendDest.remembered(of22, home))
        assertEquals("the PC is still 2.2", photos, SendDest.remembered(of22, DeviceKey.of(null, "Home  PC")))
        val moved = SendDest.moved(of22, home)!!
        assertEquals(mapOf("OFFICE" to FsLoc("D"), home.id!! to photos), SendDest.decode(moved))
        assertNull("once", SendDest.moved(moved, home))
        assertEquals("renamed", photos, SendDest.remembered(moved, home.copy(name = "Study")))
        assertEquals("another PC of the same name has its own", SendDest.INBOX, SendDest.remembered(moved, twin))
        assertNull(SendDest.moved(moved, twin))
        assertNull(SendDest.moved(null, home))
        val both = SendDest.remember(moved, twin, FsLoc("C"))
        assertEquals(listOf(photos, FsLoc("C")), listOf(SendDest.remembered(both, home), SendDest.remembered(both, twin)))
        assertEquals("chosen before the move was written", mapOf("OFFICE" to FsLoc("D"), home.id!! to FsLoc("E")),
            SendDest.decode(SendDest.remember(of22, home, FsLoc("E"))))
        val old = DeviceKey.of(null, "Home  PC")
        assertEquals("one entry per 2.2 PC", mapOf("OFFICE" to FsLoc("D"), "Home PC" to FsLoc("E")), SendDest.decode(SendDest.remember(of22, old, FsLoc("E"))))
        assertEquals(SendDest.INBOX, SendDest.remembered(of22, null as DeviceKey?))
    }
}
