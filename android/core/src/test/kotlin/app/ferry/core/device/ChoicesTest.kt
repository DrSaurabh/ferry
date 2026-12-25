package app.ferry.core.device

import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3 Ph45 (design §1.4): choices are remembered by id; a choice of 2.2 has only a name. */
class ChoicesTest {
    private val a = "aaaaaaaaaaaaaaaa"
    private val b = "bbbbbbbbbbbbbbbb"
    private fun pc(id: String?, name: String, host: String = "192.168.1.5", type: String = "pc") =
        Device(DeviceKey(id, name), type, host, 8765, "2.3.1", listOf("fs"))
    private val here = HostPort("192.168.1.5")

    @Test fun byIdOnly() {
        val stored = DeviceKey(a, "Home PC")
        assertTrue("renamed and moved", Choices.matches(stored, pc(a, "New name", "192.168.1.77"), null))
        assertFalse("same name, same address, another device", Choices.matches(stored, pc(b, "Home PC"), here))
        assertFalse("without an id nobody can say", Choices.matches(stored, pc(null, "Home PC"), here))
    }

    @Test fun aChoiceOf22ByNameOrByItsLastAddress() {
        val stored = DeviceKey(null, "Home PC")
        assertTrue("still 2.2", Choices.matches(stored, pc(null, "Home PC", "192.168.1.9"), here))
        assertTrue("updated since", Choices.matches(stored, pc(a, "Home PC", "192.168.1.9"), here))
        assertTrue("renamed before this phone knew its id", Choices.matches(stored, pc(a, "Study"), here))
        assertFalse(Choices.matches(stored, pc(a, "Study", "192.168.1.9"), here))
        assertFalse("a phone of that name", Choices.matches(stored, pc(a, "Home PC", type = "phone"), here))
        assertFalse("the TV has that address now", Choices.matches(stored, pc(a, "TV", type = "tv"), here))
        assertTrue("the same name written with other blanks", Choices.matches(DeviceKey(null, " Home  PC"), pc(a, "Home PC", "192.168.1.9"), null))
    }

    @Test fun nothingChosen() {
        assertTrue(Choices.matches(null, pc(a, "Home PC"), here))
        assertFalse(Choices.matches(null, pc(a, "Home PC"), null))
    }

    @Test fun aFolderMovesFromTheNameToTheId() {
        val map = linkedMapOf("OFFICE" to FsLoc("C"), "Home PC" to FsLoc("pictures", listOf("2026")), "Third" to FsLoc("D"))
        val moved = Choices.migrateDest(map, pc(a, "Home PC"))
        assertEquals(listOf("OFFICE", a, "Third"), moved.keys.toList())
        assertEquals(FsLoc("pictures", listOf("2026")), moved[a])
        assertEquals("only once", moved, Choices.migrateDest(moved, pc(a, "Home PC")))
    }

    @Test fun whatIsUnderTheIdWins() {
        val map = linkedMapOf("Home PC" to FsLoc("C"), a to FsLoc("D"))
        assertEquals(mapOf(a to FsLoc("D")), Choices.migrateDest(map, pc(a, "Home PC")))
    }

    @Test fun nothingMovesWithoutAnIdOrForAnotherDevice() {
        val map = mapOf("Home PC" to FsLoc("C"), b to FsLoc("D"))
        assertEquals(map, Choices.migrateDest(map, pc(null, "Home PC")))
        assertEquals(map, Choices.migrateDest(map, pc(a, "Study")))
        assertEquals(map, Choices.migrateDest(map, pc(a, "Home PC", type = "phone")))
    }
}
