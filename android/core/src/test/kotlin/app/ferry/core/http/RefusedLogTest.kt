package app.ferry.core.http

import org.junit.Assert.assertEquals
import org.junit.Test

/** `refused` lines: first per (peer, reason) per hour, then one with `count=` (design §7.1, PC `RefusedLog`). */
class RefusedLogTest {
    @Test fun firstPerHourThenCount() {
        var now = 0L
        val lines = mutableListOf<String>()
        val log = RefusedLog({ p, s, r, c -> lines += "$p $s $r $c" }, nowMs = { now })
        log.note("192.168.2.5", "tv", "not_home_network")
        repeat(5) { now += 1000; log.note("192.168.2.5", "tv", "not_home_network") }
        log.note("192.168.2.5", "tv", "origin")
        log.note("192.168.2.6", "discovery", "not_home_network")
        now += 3_600_000
        log.note("192.168.2.5", "tv", "not_home_network")
        assertEquals(
            listOf("192.168.2.5 tv not_home_network 0", "192.168.2.5 tv origin 0", "192.168.2.6 discovery not_home_network 0", "192.168.2.5 tv not_home_network 5"),
            lines,
        )
    }
}
