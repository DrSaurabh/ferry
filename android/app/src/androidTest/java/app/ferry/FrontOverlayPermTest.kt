package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Probe
import app.ferry.service.TvStandbyService
import app.ferry.ui.tv.CastReceiverHost
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph29c (R25, design §5.4, M201; plan R25 [PS207]) I-T (tv suite, API 30 = Fire OS 8: the start is allowed only with the overlay permission; the host sets it with appops deny / allow).
 * Bring-to-front is **host-driven**: instrumentation may hold background-start privileges, so this class only opens
 * Ferry once (the standby listener starts, `tv_opened_once` is set) and the suite's host step
 * (`run_instrumented.sh` `front_check`) does the rest: `am start`, `input keyevent HOME`, POST `front` through
 * `adb forward`, and checks the answer against the resumed activity in `dumpsys activity activities`.
 */
@RunWith(AndroidJUnit4::class)
class FrontOverlayPermTest {
    @Test
    fun ferryOpenedOnceStartsTheStandbyListener() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        LaunchHelpers.launch().use {
            SendHelpers.waitUntil("standby service running", 15_000) { TvStandbyService.running }
            SendHelpers.waitUntil("cast receiver listening", 10_000) { CastReceiverHost.listening }
            assertTrue(SendHelpers.logged("standby state=start reason=activity"))
            assertTrue(AppGraph.prefs.tvOpenedOnce && AppGraph.prefs.tvStandby)
            Probe.record("front_prep", "api=${android.os.Build.VERSION.SDK_INT} standby=running")
        }
    }
}
