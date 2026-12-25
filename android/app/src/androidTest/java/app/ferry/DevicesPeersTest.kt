package app.ferry

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.device.DeviceId
import app.ferry.core.device.DeviceKey
import app.ferry.probe.Probe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3 Ph45 (CP320, PR2): devices no broadcast reaches come in by the debug extra, at the start and while running; the app's own id. */
@RunWith(AndroidJUnit4::class)
class DevicesPeersTest {
    private val pcB = HostPort.parse(SendHelpers.pcB)!!
    private val pcF = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))!!

    private fun intent(peers: String) = Intent(Probe.context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PEERS, peers).also { i ->
        Probe.arg(DeviceMode.EXTRA_NET, "").takeIf { it.isNotEmpty() }?.let { i.putExtra(DeviceMode.EXTRA_NET, it) }
    }

    private fun listed(): Map<HostPort, String?> = runBlocking { AppGraph.devices.refresh(); AppGraph.devices.list.value.associate { it.address to it.key.id } }

    @Test fun peersFromTheExtraAreAskedWhoTheyAre() {
        val mine = AppGraph.prefs.deviceId
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        assertTrue(DeviceId.ok(mine))
        assertEquals("kept by clear()", mine, AppGraph.prefs.deviceId)
        val sc = ActivityScenario.launch<MainActivity>(intent("$pcB"))
        try {
            SendHelpers.waitUntil("PC-A connected", 60_000) { AppGraph.connection.api() != null }
            val first = listed()
            Probe.record("devices", AppGraph.devices.list.value.map { "${it.type} ${it.version} ${it.address}" })
            val idB = first[pcB]
            val idA = first[HostPort.parse(Probe.pc)!!]
            assertTrue("$first", DeviceId.ok(idA) && DeviceId.ok(idB))
            assertNotEquals("every PC of the test has its own id (CP321)", idA, idB)
            assertTrue(pcF !in first)
            // the device itself, not whoever answers at an address
            val b = runBlocking { AppGraph.devices.find(DeviceKey(idB, "?")) }!!
            assertEquals(pcB, b.api.base)
            assertNull(runBlocking { AppGraph.devices.find(DeviceKey("0123456789abcdef", b.key.name)) })
            // while running
            sc.onActivity { it.startActivity(intent("$pcB,$pcF")) }
            SendHelpers.waitUntil("the new extra", 15_000) { pcF in AppGraph.debugPeers }
            assertTrue(DeviceId.ok(listed()[pcF]))
        } finally {
            AppGraph.debugPeers = emptyList()
            sc.close()
        }
    }
}
