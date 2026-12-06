package app.ferry

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.net.HomePeerRule
import app.ferry.probe.Probe
import app.ferry.ui.tv.CastReceiverHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Phone and TV suites (Ph21b; CP251(b) [E210], CP227): the app reaches its own servers through the emulator's
 * non-loopback address (e.g. 10.0.2.15/16) with 200 — the cast file server and the TV receiver on 8766 (TV mode,
 * or the debug receiver on the phone). It records what `HomeNetworks` reports (the `net.ifaces` lines, written into
 * the build log) and whether that address lies in a reported Wi-Fi/Ethernet network; when none is reported it
 * asserts the `net.ifaces used=none` line instead of the network (the own-address rule, B225, still answers).
 */
@RunWith(AndroidJUnit4::class)
class OwnAddressTest {
    @Test
    fun ownServersAnswerThroughTheNonLoopbackAddress() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val i = Intent(Probe.context, MainActivity::class.java).putExtra(DeviceMode.EXTRA_CAST_RECEIVER, true)
        Probe.arg(DeviceMode.EXTRA_NET, "").takeIf { it.isNotEmpty() }?.let { i.putExtra(DeviceMode.EXTRA_NET, it) }
        ActivityScenario.launch<MainActivity>(i).use {
            SendHelpers.waitUntil("cast receiver listening", 15_000) { CastReceiverHost.listening }
            SendHelpers.waitUntil("a chosen network with an IPv4 address", 15_000) { AppGraph.network.chosen.value?.ipv4 != null }
            val own = AppGraph.network.chosen.value!!.ipv4!!.hostAddress!!
            val ifaces = AppGraph.ringLog.snapshot().filter { it.contains("net.ifaces") }
            val nets = AppGraph.homeNetworks.nets
            val inHome = nets.any { it.contains(HomePeerRule.toInt(InetAddress.getByName(own) as Inet4Address)) }
            Probe.record("own_address", "ip=$own kind=${AppGraph.network.chosen.value?.kind} nets=$nets in_home_nets=$inHome tv=${AppGraph.isTv}")
            Probe.record("own_address_ifaces", ifaces)
            println("FERRY_NOTE OwnAddressTest: ip=$own nets=$nets in_home_nets=$inHome ifaces=$ifaces")
            if (nets.isEmpty()) {
                assertTrue("no home network reported, so 'net.ifaces used=none' must be logged: $ifaces", ifaces.any { it.contains("used=none") })
            }

            // the TV receiver (8766) through the own address
            val state = ServerSafetyHelpers.raw(own, CastReceiverHost.PORT, "GET /api/v1/state HTTP/1.1\r\nHost: $own:${CastReceiverHost.PORT}\r\n\r\n")
            Probe.record("own_address_tv_state", "code=${state.code}")
            assertEquals(200, state.code)

            // the phone cast file server through the own address
            ServerSafetyHelpers.withFileServer { srv ->
                val url = srv.urlFor(0, own)
                val port = url.substringAfter("$own:").substringBefore('/').toInt()
                val r = ServerSafetyHelpers.raw(own, port, "GET ${url.substringAfter(":$port")} HTTP/1.1\r\nHost: $own:$port\r\n\r\n")
                Probe.record("own_address_cast_file", "code=${r.code}")
                assertEquals(200, r.code)
            }
            val refused = AppGraph.ringLog.snapshot().filter { it.contains("refused") && it.contains("peer=$own") }
            assertTrue("own address refused: $refused", refused.isEmpty())
        }
    }
}
