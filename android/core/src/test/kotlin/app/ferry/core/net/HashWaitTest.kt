package app.ferry.core.net

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** 2.3 Ph45 (design §2.3). */
class HashWaitTest {
    @Test fun thirtySecondsAndOneMoreForEveryTenMegabytes() {
        assertEquals(30_000L, HashWait.ms(0))
        assertEquals(30_000L, HashWait.ms(9_999_999))
        assertEquals(31_000L, HashWait.ms(10_000_000))
        assertEquals(230_000L, HashWait.ms(2_000_000_000))
    }

    @Test fun aTimeOutIsAskedOnceMore() = runBlocking {
        val asked = mutableListOf<Long>()
        val late = { FerryException.Timeout("response", IOException("late")) }
        assertEquals("abc", HashWait.ask(10_000_000) { asked += it; if (asked.size == 1) throw late() else "abc" })
        assertEquals(listOf(31_000L, 31_000L), asked)
        asked.clear()
        try {
            HashWait.ask<String>(0) { asked += it; throw late() }
            fail()
        } catch (e: FerryException.Timeout) {
            assertEquals(2, asked.size)
        }
        asked.clear()
        try {
            HashWait.ask<String>(0) { asked += it; throw FerryException.Http(404, null) }
            fail()
        } catch (e: FerryException.Http) {
            assertEquals("an answer is an answer", 1, asked.size)
        }
    }
}
