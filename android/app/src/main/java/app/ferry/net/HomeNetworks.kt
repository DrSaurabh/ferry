package app.ferry.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.ferry.core.http.RefusedLog
import app.ferry.core.net.HomePeerRule
import app.ferry.core.net.Ipv4Net
import app.ferry.core.net.Refusal
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * S1 on the phone and the TV (design §7.1, M203; plan §2.3): which peers Ferry's servers answer.
 * The home networks = the IPv4 link addresses of every network whose capabilities have `TRANSPORT_WIFI` or
 * `TRANSPORT_ETHERNET` and not `TRANSPORT_VPN` (cellular and VPN addresses never count, even if private), kept
 * only when private ([HomePeerRule.homeNet]). Plus this device's own IPv4 addresses (a connection to itself, as
 * loopback; B225).
 *
 * The `NetworkCallback` is registered only while one of Ferry's servers runs ([acquire]/[release], M203(e)).
 * Every change writes `net.ifaces` lines (one per network, then `nets=… reason=ok|none`), so "PC not found"
 * and refused peers can be explained from the log (CP227). A refused peer re-reads the list at most once per 10 s.
 */
class HomeNetworks(
    private val ctx: Context,
    private val event: (String, Array<Pair<String, Any?>>) -> Unit,
) {
    private val cm get() = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Volatile var nets: List<Ipv4Net> = emptyList()
        private set
    @Volatile private var own: Set<Int> = emptySet()
    @Volatile private var lastRefreshMs = 0L
    private var lastLog: List<String> = emptyList()
    private var users = 0
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Debug only (CP207, `app.ferry.debug.TREAT_LOOPBACK_AS_FOREIGN`): 127.0.0.1 is refused like a foreign peer. */
    @Volatile var treatLoopbackAsForeign = false

    /** Writes the rate-limited `refused` lines of every server (design §7.1). */
    private val refusedLog = RefusedLog({ peer, server, reason, count ->
        val kv = mutableListOf<Pair<String, Any?>>("server" to server, "peer" to peer, "reason" to reason)
        if (count > 0) kv += "count" to count
        event("refused", kv.toTypedArray())
    })

    /** The S1 rule for one peer: null = answer. */
    fun decide(peer: InetAddress): Refusal? {
        if (treatLoopbackAsForeign && peer is Inet4Address && peer.isLoopbackAddress) return Refusal.NotHome
        val r = HomePeerRule.decide(peer, nets, own)
        if (r != Refusal.NotHome) return r
        val now = System.nanoTime() / 1_000_000
        if (now - lastRefreshMs < REFUSED_REFRESH_MS) return r
        refresh() // the network may just have changed (M204 analogue: once per 10 s after a refusal)
        return HomePeerRule.decide(peer, nets, own)
    }

    /** `onRefused` for the server named [server] (`tv`, `cast`, `discovery`, `setup`). */
    fun refusedBy(server: String): (String, Refusal) -> Unit = { peer, r -> refusedLog.note(peer, server, r.reason) }

    /** A server starts: read the list now and follow changes until the last [release]. */
    @Synchronized
    fun acquire() {
        users++
        if (users > 1) return
        refresh()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = refresh()
        }
        try {
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
            callback = cb
        } catch (e: RuntimeException) {
            event("diag", arrayOf<Pair<String, Any?>>("tag" to "net", "msg" to "home network callback not registered: $e"))
        }
    }

    @Synchronized
    fun release() {
        if (users == 0) return
        users--
        if (users > 0) return
        callback?.let { cb -> try { cm.unregisterNetworkCallback(cb) } catch (e: RuntimeException) { } }
        callback = null
    }

    /** Reads the networks and own addresses again; logs `net.ifaces` when the picture changed. */
    @Synchronized
    fun refresh() {
        lastRefreshMs = System.nanoTime() / 1_000_000
        val found = ArrayList<Ipv4Net>()
        val lines = ArrayList<List<Pair<String, Any?>>>()
        @Suppress("DEPRECATION") // allNetworks: the one call that also works on API 25
        val all = try { cm.allNetworks.toList() } catch (e: RuntimeException) { emptyList() }
        for (n in all) {
            val caps = try { cm.getNetworkCapabilities(n) } catch (e: RuntimeException) { null } ?: continue
            val lp = try { cm.getLinkProperties(n) } catch (e: RuntimeException) { null } ?: continue
            val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val type = when {
                vpn -> "vpn"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                else -> "other"
            }
            for (la in lp.linkAddresses) {
                val a = la.address as? Inet4Address ?: continue
                val net = HomePeerRule.homeNet(a, la.prefixLength)
                val why = when {
                    type != "wifi" && type != "ethernet" -> "type"
                    net == null -> "not_private"
                    else -> null
                }
                if (why == null && net != null && net !in found) found += net
                lines.add(
                    listOfNotNull<Pair<String, Any?>>(
                        "name" to (lp.interfaceName ?: "?"), "type" to type, "prefix" to la.prefixLength,
                        "used" to (if (why == null) "yes" else "no"), why?.let { "why" to it },
                    ),
                )
            }
        }
        nets = found
        own = ownAddresses()
        val summary = listOf<Pair<String, Any?>>(
            "nets" to (if (found.isEmpty()) "-" else found.joinToString(",")),
            "reason" to (if (found.isEmpty()) "none" else "ok"),
        )
        val key = (lines + listOf(summary)).map { it.toString() }
        if (key != lastLog) {
            lastLog = key
            for (l in lines) event("net.ifaces", l.toTypedArray())
            if (found.isEmpty()) event("net.ifaces", arrayOf<Pair<String, Any?>>("used" to "none"))
            event("net.ifaces", summary.toTypedArray())
        }
    }

    /**
     * B7 (CO208): this phone's address on the home network (for "type 192.168.1.23:8767" on another device): the same
     * networks as [refresh] uses, so an address that Ferry's own servers would refuse (VPN, mobile data) is never shown.
     */
    fun homeAddress(): String? {
        @Suppress("DEPRECATION")
        val all = try { listOfNotNull(cm.activeNetwork) + cm.allNetworks } catch (e: RuntimeException) { emptyList() }
        for (n in all) {
            val caps = try { cm.getNetworkCapabilities(n) } catch (e: RuntimeException) { null } ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
            val lp = try { cm.getLinkProperties(n) } catch (e: RuntimeException) { null } ?: continue
            for (la in lp.linkAddresses) {
                val a = la.address as? Inet4Address ?: continue
                if (HomePeerRule.homeNet(a, la.prefixLength) != null) return a.hostAddress
            }
        }
        return null
    }

    private fun ownAddresses(): Set<Int> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .flatMap { i -> i.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress }
            .map { HomePeerRule.toInt(it) }.toSet()
    } catch (e: Exception) {
        emptySet()
    }

    private companion object {
        const val REFUSED_REFRESH_MS = 10_000L
    }
}
