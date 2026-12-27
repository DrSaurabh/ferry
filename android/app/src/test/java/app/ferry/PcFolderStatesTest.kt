package app.ferry

import app.ferry.core.device.DeviceKey
import app.ferry.core.fs.FsLoc
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.pc.PcFolderStates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/** B7 (CO211, R207): what is kept of a PC folder, and when it goes. */
class PcFolderStatesTest {
    private val den = DeviceKey("aaaaaaaaaaaaaaaa", "Den")

    @Test
    fun keptForTheSamePcOnly() {
        val s = PcFolderStates()
        val loc = FsLoc("downloads")
        val stack = listOf(Screen.PcRoot, Screen.PcFolder(loc))
        assertEquals(null, s.pc(null))
        assertEquals("aaaaaaaaaaaaaaaa", s.pc(den))
        val a = s.of(loc, stack)
        a.selected = setOf("x.jpg")
        assertEquals("away for a moment", den.key, s.pc(null))
        assertSame(a, s.of(loc, stack))
        assertEquals("renamed", den.key, s.pc(den.copy(name = "Study")))
        assertSame(a, s.of(loc, stack))
        assertEquals("another PC, though it has the same name", "bbbbbbbbbbbbbbbb", s.pc(DeviceKey("bbbbbbbbbbbbbbbb", "Den")))
        val b = s.of(loc, stack)
        assertNotSame("the other PC's folder starts clean", a, b)
        assertEquals(emptySet<String>(), b.selected)
        assertNotSame("left with Back", b, s.apply { of(FsLoc("T"), listOf(Screen.PcRoot)) }.of(loc, stack))
    }
}
