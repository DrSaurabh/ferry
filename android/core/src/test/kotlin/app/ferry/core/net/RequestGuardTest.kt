package app.ferry.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** M202 on the phone/TV servers (plan §1.2 M202): Host must be a number address, no web-page requests. */
class RequestGuardTest {
    private fun check(vararg h: Pair<String, String>) = RequestGuard.check(h.toMap())

    @Test fun nativeClientsPass() {
        assertNull(check("host" to "192.168.1.23:8766", "user-agent" to "okhttp/4.12.0"))
        assertNull(check("host" to "127.0.0.1:8767"))
        assertNull(check("host" to "localhost"))
        assertNull(check("host" to "LOCALHOST:8766"))
        assertNull(check()) // HTTP/1.0 tool without Host
    }

    @Test fun browserNavigationPasses() {
        assertNull(check("host" to "192.168.1.23:8766", "accept" to "text/html", "sec-fetch-site" to "none"))
        assertNull(check("host" to "192.168.1.23:8766", "sec-fetch-site" to "same-origin"))
    }

    @Test fun namesAreRefusedAsHost() {
        assertEquals(Refusal.Host, check("host" to "evil.example"))
        assertEquals(Refusal.Host, check("host" to "evil.example:8766"))
        assertEquals(Refusal.Host, check("host" to "ferry-tv.local"))
        assertEquals(Refusal.Host, check("host" to "[::1]:8766"))
        assertEquals(Refusal.Host, check("host" to "300.1.1.1"))
        assertEquals(Refusal.Host, check("host" to "1.2.3.4.5"))
        assertEquals(Refusal.Host, check("host" to ""))
    }

    @Test fun webPagesAreRefusedAsOrigin() {
        assertEquals(Refusal.Origin, check("host" to "192.168.1.23:8766", "origin" to "http://evil"))
        assertEquals(Refusal.Origin, check("host" to "192.168.1.23:8766", "origin" to "null"))
        assertEquals(Refusal.Origin, check("host" to "192.168.1.23:8766", "sec-fetch-site" to "cross-site"))
        assertEquals(Refusal.Origin, check("host" to "192.168.1.23:8766", "sec-fetch-site" to "same-site"))
    }

    /** H202. */
    @Test fun aPictureInAForeignPageIsRefused() {
        val h = "host" to "192.168.1.23:8767"
        for (r in listOf("http://evil.example/", "https://evil.example/a?b=http://192.168.1.23/", "http://192.168.1.23@evil.example/", "http://192.168.1.99:8767/")) {
            assertEquals(r, Refusal.Origin, check(h, "referer" to r))
        }
        for (r in listOf("http://192.168.1.23:8767/", "HTTP://192.168.1.23:8767/tv", "android-app://com.example/", "about:blank", "")) {
            assertNull(r, check(h, "referer" to r))
        }
    }
}
