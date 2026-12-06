package app.ferry.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

/** S1/M203 table (design §7.1, plan §1.2 M203): which peers the phone/TV servers answer. */
class HomePeerRuleTest {
    private fun ip(s: String): InetAddress = InetAddress.getByName(s)
    private fun v4(s: String) = ip(s) as Inet4Address

    /** What `HomeNetworks` would build from a Wi-Fi 192.168.1.23/24 and an Ethernet 10.0.2.15/24. */
    private val home = listOfNotNull(HomePeerRule.homeNet(v4("192.168.1.23"), 24), HomePeerRule.homeNet(v4("10.0.2.15"), 24))

    @Test fun table() {
        val rows = listOf(
            "127.0.0.1" to null, // CP206: the same device
            "192.168.1.30" to null, // same Wi-Fi
            "192.168.1.255" to null,
            "10.0.2.2" to null, // emulator host on the Ethernet/Wi-Fi network
            "192.168.2.30" to Refusal.NotHome, // guest Wi-Fi in another subnet
            "10.0.3.2" to Refusal.NotHome,
            "8.8.8.8" to Refusal.NotHome, // public
            "100.64.1.5" to Refusal.NotHome, // CGNAT
            "169.254.10.20" to Refusal.NotHome, // link-local (M203c)
            "::1" to Refusal.Ipv6, // M203a
            "fe80::1" to Refusal.Ipv6,
            "2001:db8::5" to Refusal.Ipv6,
        )
        for ((peer, expected) in rows) assertEquals("peer $peer", expected, HomePeerRule.decide(ip(peer), home))
    }

    @Test fun ipv4MappedIpv6IsUnmappedByJava() {
        val mapped = InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, -64, -88, 1, 30))
        assertTrue(mapped is Inet4Address)
        assertNull(HomePeerRule.decide(mapped, home))
    }

    @Test fun cellularVpnLinkLocalAndCgnatNetworksNeverBecomeHome() {
        // HomeNetworks never passes cellular/VPN networks; and even an address list with non-private ones keeps none.
        assertNull(HomePeerRule.homeNet(v4("100.70.3.4"), 10)) // CGNAT carrier address
        assertNull(HomePeerRule.homeNet(v4("169.254.3.4"), 16)) // link-local
        assertNull(HomePeerRule.homeNet(v4("25.1.2.3"), 24)) // public
        assertNull(HomePeerRule.homeNet(v4("127.0.0.1"), 8))
        assertEquals(Refusal.NotHome, HomePeerRule.decide(ip("100.70.3.9"), emptyList()))
    }

    @Test fun ownAddressesAreTheSameDevice() {
        val own = setOf(HomePeerRule.toInt(v4("100.70.3.4")))
        assertNull(HomePeerRule.decide(ip("100.70.3.4"), emptyList(), own))
        assertEquals(Refusal.NotHome, HomePeerRule.decide(ip("100.70.3.5"), emptyList(), own))
    }

    @Test fun wideOrBrokenPrefixesBecomeTheSlash24() {
        val n = HomePeerRule.homeNet(v4("10.1.2.3"), 8)!!
        assertEquals(24, n.prefix)
        assertTrue(n.contains(HomePeerRule.toInt(v4("10.1.2.200"))))
        assertFalse(n.contains(HomePeerRule.toInt(v4("10.1.3.1"))))
        assertEquals("10.1.2.0/24", n.toString())
        assertEquals(16, HomePeerRule.homeNet(v4("172.16.5.5"), 16)!!.prefix)
        assertEquals(24, HomePeerRule.homeNet(v4("192.168.0.9"), 0)!!.prefix)
    }

    @Test fun privateRanges() {
        for (s in listOf("10.0.0.1", "172.16.0.1", "172.31.255.1", "192.168.0.1")) assertTrue(s, HomePeerRule.isPrivate(HomePeerRule.toInt(v4(s))))
        for (s in listOf("172.15.0.1", "172.32.0.1", "192.169.0.1", "11.0.0.1")) assertFalse(s, HomePeerRule.isPrivate(HomePeerRule.toInt(v4(s))))
    }

    @Test fun loopbackOnlyDefault() {
        assertNull(HomePeerRule.loopbackOnly(ip("127.0.0.1")))
        assertEquals(Refusal.NotHome, HomePeerRule.loopbackOnly(ip("192.168.1.30")))
        assertEquals(Refusal.Ipv6, HomePeerRule.loopbackOnly(ip("::1")))
    }
}
