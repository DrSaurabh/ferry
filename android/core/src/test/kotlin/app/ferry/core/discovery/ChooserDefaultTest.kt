package app.ferry.core.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ph32 (M3; plan §1 row M3 `ChooserDefaultTest`): chooser default memory. */
class ChooserDefaultTest {
    private data class Dev(val name: String)
    private val k: (Dev) -> String = { it.name }
    private val a = Dev("Living room TV")
    private val b = Dev("Bedroom TV")

    @Test fun oneFoundIsUsedWithoutAChooser() {
        assertEquals(a, ChooserDefault.pick(listOf(a), null, k))
        assertEquals(a, ChooserDefault.pick(listOf(a), "Bedroom TV", k)) // the default is away: the one found
        assertFalse(ChooserDefault.showsChooser(listOf(a)))
    }

    @Test fun severalFoundUseTheRememberedDefault() {
        assertTrue(ChooserDefault.showsChooser(listOf(a, b)))
        assertNull(ChooserDefault.pick(listOf(a, b), null, k)) // nothing remembered: ask
        val remembered = ChooserDefault.choose(b, k)
        assertEquals(b, ChooserDefault.pick(listOf(a, b), remembered, k))
        assertEquals(b, ChooserDefault.pick(listOf(b, a), remembered, k)) // order of discovery does not matter
        assertNull(ChooserDefault.pick(listOf(a, Dev("Kitchen TV")), remembered, k)) // default not found: ask
    }

    @Test fun noneFound() {
        assertNull(ChooserDefault.pick(emptyList<Dev>(), "Living room TV", k))
        assertFalse(ChooserDefault.showsChooser(emptyList<Dev>()))
    }

    /** 2.3 (design §1.1): equal names are allowed; the end of the address is shown only then. */
    @Test
    fun equalNamesGetTheEndOfTheAddress() {
        val found = listOf("Home PC" to "192.168.1.5", "Office" to "192.168.1.6", "Home PC" to "192.168.1.77")
        assertEquals(listOf("Home PC · .5", "Office", "Home PC · .77"), ChooserDefault.labels(found, { it.first }, { it.second }))
    }
}
