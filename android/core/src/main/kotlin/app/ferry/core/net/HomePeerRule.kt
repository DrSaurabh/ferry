package app.ferry.core.net

import java.net.Inet4Address
import java.net.InetAddress

/** Why a server did not answer (design §7.1, M202, M203, M232; `refused reason=<reason>`). */
enum class Refusal(val reason: String) {
    NotHome("not_home_network"), Ipv6("ipv6"), Host("host"), Origin("origin"), Busy("busy");
}

/** An IPv4 network: [address] (any address inside it) and [prefix] length 0..32. */
data class Ipv4Net(val address: Int, val prefix: Int) {
    private val mask: Int get() = if (prefix <= 0) 0 else -1 shl (32 - prefix.coerceAtMost(32))

    fun contains(ip: Int): Boolean = (ip and mask) == (address and mask)

    override fun toString(): String = "${HomePeerRule.dotted(address and mask)}/$prefix"
}

/**
 * S1 on the phone and the TV (design §7.1, M203; plan §2.3): a peer is answered only if it is an IPv4 address
 * (`::ffff:a.b.c.d` is unmapped by Java before we see it) and it is `127.0.0.1` (the same device, CP206 / H173),
 * one of this device's own addresses, or inside one of [nets] (the home Wi-Fi/Ethernet networks `HomeNetworks`
 * reports; only private RFC 1918 networks are kept by [homeNet]). Everything else is refused before a byte is read.
 */
object HomePeerRule {
    /** null = answer the peer. [own] = this device's own IPv4 addresses (a connection to itself, B225). */
    fun decide(peer: InetAddress, nets: List<Ipv4Net>, own: Set<Int> = emptySet()): Refusal? {
        if (peer !is Inet4Address) return Refusal.Ipv6
        val ip = toInt(peer)
        if (peer.isLoopbackAddress) return null
        if (ip in own) return null
        if (!isPrivate(ip)) return Refusal.NotHome
        return if (nets.any { it.contains(ip) }) null else Refusal.NotHome
    }

    /** May Ferry itself call [a] (CO306)? The home networks' private addresses and this device, nothing on the internet. */
    fun mayCall(a: InetAddress): Boolean = a.isLoopbackAddress || a is Inet4Address && isPrivate(toInt(a))

    /** Only loopback is home: the default of every server that was given no network list (tests, probes). */
    val loopbackOnly: (InetAddress) -> Refusal? = { decide(it, emptyList()) }

    /**
     * The home network around an interface address, or null when the address is not private (link-local
     * 169.254/16, CGNAT 100.64/10, public, loopback: M203). A prefix outside 16..32 (a /8 office network, a
     * broken value) becomes the /24 around the address, as on the PC (M204).
     */
    fun homeNet(address: Inet4Address, prefix: Int): Ipv4Net? {
        val ip = toInt(address)
        if (!isPrivate(ip)) return null
        return Ipv4Net(ip, if (prefix in 16..32) prefix else 24)
    }

    /** RFC 1918: 10/8, 172.16/12, 192.168/16. */
    fun isPrivate(ip: Int): Boolean {
        val a = (ip ushr 24) and 0xff
        val b = (ip ushr 16) and 0xff
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }

    fun toInt(a: Inet4Address): Int {
        val b = a.address
        return ((b[0].toInt() and 0xff) shl 24) or ((b[1].toInt() and 0xff) shl 16) or
            ((b[2].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff)
    }

    fun dotted(ip: Int): String = "${(ip ushr 24) and 0xff}.${(ip ushr 16) and 0xff}.${(ip ushr 8) and 0xff}.${ip and 0xff}"
}
