package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.media.DownloadSinks
import app.ferry.probe.Probe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 Ph47 (design §3.2), Android 7.1 to 9: a phone that was updated from 2.2 lets Ferry read photos, but not save yet. Opening
 * Ferry is enough: Android gives the rest of the same permission group without a question. The suite takes the right away before.
 */
@RunWith(AndroidJUnit4::class)
class SharePermissionTest {
    private val name = "sp" + System.currentTimeMillis() % 10_000_000 + ".txt"

    @After fun tidy() {
        ShareClient.waitOff()
        PublicFolders.list(DownloadSinks.Place.Downloads).filter { it.name == name }.forEach { it.delete() }
    }

    @Test fun openingFerryIsEnough() {
        assertFalse("taken away by the suite", DownloadSinks.mayWrite(Probe.context))
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        ShareClient.launch().use {
            SendHelpers.waitUntil("the right to save", 15_000) { DownloadSinks.mayWrite(Probe.context) }
            assertEquals(200, ShareClient.send(name, ByteArray(5_000), "ffff;1;1").code)
        }
    }
}
