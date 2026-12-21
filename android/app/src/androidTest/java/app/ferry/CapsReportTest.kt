package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.probe.Probe
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.TvCaps
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TV suite (Ph16, M7, U7): decoder caps in state v2 and in the log. The x86 TV emulator may list only software /
 * goldfish decoders (plan risk, **uncertain**): then the caps are null and the log says "software decoders only";
 * with a hardware decoder at least one codec reports a size. Which case the image shows is recorded (`caps_case`).
 */
@RunWith(AndroidJUnit4::class)
class CapsReportTest {
    @Test
    fun capsAreReportedAndLogged() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use {
            SendHelpers.waitUntil("cast receiver listening", 15_000) { CastReceiverHost.listening }
            SendHelpers.waitUntil("caps logged at start", 15_000) { SendHelpers.logged("caps codec=avc") }
            val s = runBlocking { CastClient(AppGraph.httpClient(), HostPort("127.0.0.1", CastReceiverHost.PORT)).stateV2() }
            val hw = TvCaps.hardwareNames
            Probe.record("caps", s.caps)
            Probe.record("caps_case", if (hw.isEmpty()) "software only" else "hardware: $hw")
            assertEquals(app.ferry.core.cast.ControlV3.API, s.api) // Ph29a: api 3
            assertEquals(TvCaps.info(), s.caps)
            if (hw.isEmpty()) {
                assertTrue("software-only log line", SendHelpers.logged("software decoders only"))
                assertEquals(null, s.caps.avcMax)
            } else {
                assertTrue("a hardware decoder reports a size: ${s.caps}", s.caps.avcMax != null || s.caps.hevcMax != null || s.caps.vp9Max != null)
            }
        }
    }
}
