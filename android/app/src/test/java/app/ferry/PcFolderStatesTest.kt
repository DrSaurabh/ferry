package app.ferry

import app.ferry.core.fs.FsLoc
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.pc.PcFolderStates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/** B7 (CO211, R207): what is kept of a PC folder, and when it goes. */
class PcFolderStatesTest {
    @Test
    fun keptForTheSamePcOnly() {
        val s = PcFolderStates()
        val loc = FsLoc("downloads")
        val stack = listOf(Screen.PcRoot, Screen.PcFolder(loc))
        assertEquals(null, s.pc(null))
        assertEquals("Den", s.pc("Den"))
        val a = s.of(loc, stack)
        a.selected = setOf("x.jpg")
        assertEquals("away for a moment", "Den", s.pc(null))
        assertSame(a, s.of(loc, stack))
        assertEquals("Den", s.pc("Den"))
        assertSame(a, s.of(loc, stack))
        assertEquals("Office", s.pc("Office"))
        val b = s.of(loc, stack)
        assertNotSame("the other PC's folder starts clean", a, b)
        assertEquals(emptySet<String>(), b.selected)
        assertNotSame("left with Back", b, s.apply { of(FsLoc("T"), listOf(Screen.PcRoot)) }.of(loc, stack))
    }
}
