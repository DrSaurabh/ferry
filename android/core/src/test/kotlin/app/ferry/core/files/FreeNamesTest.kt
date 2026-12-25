package app.ferry.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 2.3 Ph46 (design §3.2): the names a file gets when its own is taken. */
class FreeNamesTest {
    private val now = Calendar.getInstance().apply { set(2026, 11, 25, 14, 32, 7) }.timeInMillis

    @Test fun numbered() {
        assertEquals("a.jpg", FreeNames.numbered("a.jpg", 0))
        assertEquals("a (1).jpg", FreeNames.numbered("a.jpg", 1))
        assertEquals("a.tar (12).gz", FreeNames.numbered("a.tar.gz", 12))
        assertEquals("README (2)", FreeNames.numbered("README", 2))
    }

    @Test fun dated() {
        assertEquals("a 2026-12-25 14.32.07.jpg", FreeNames.dated("a.jpg", now, 0))
        assertEquals("a 2026-12-25 14.32.07 (3).jpg", FreeNames.dated("a.jpg", now, 3))
        assertEquals("README 2026-12-25 14.32.07", FreeNames.dated("README", now, 0))
    }

    @Test fun madeFrom() {
        for (n in listOf(0, 1, 40)) assertTrue(FreeNames.madeFrom("a.jpg", FreeNames.numbered("a.jpg", n)))
        for (n in listOf(0, 1)) assertTrue(FreeNames.madeFrom("a.jpg", FreeNames.dated("a.jpg", now, n)))
        assertTrue("MediaStore's own number after our date", FreeNames.madeFrom("a.jpg", "a 2026-12-25 14.32.07 (1).jpg"))
        for (x in listOf("b.jpg", "a (1).png", "ab.jpg", "a (x).jpg", "a copy.jpg", "a", ".jpg", "a (1) (2) x.jpg")) assertFalse(x, FreeNames.madeFrom("a.jpg", x))
    }

    @Test fun sha256() = assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", FreeNames.sha256("abc".byteInputStream()))
}
