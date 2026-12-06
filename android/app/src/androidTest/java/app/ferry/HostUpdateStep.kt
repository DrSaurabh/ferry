package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Probe
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph21d (CP247 [E206]): a no-op class, the LAST line of `phone.txt` and `tv.txt`. It only gives the host its `after`
 * step `update_from_21` (2.1.185 → this run's release APK, `android/ci/update_from_21.py`), which removes the debug
 * app: nothing may follow it in a suite.
 */
@RunWith(AndroidJUnit4::class)
class HostUpdateStep {
    @Test
    fun hostStepFollows() {
        Probe.record("host_update_step", "next: update_from_21 (host)")
    }
}
