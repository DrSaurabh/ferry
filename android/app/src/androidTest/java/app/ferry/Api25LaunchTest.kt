package app.ferry

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * API 25 suite (plan §4.14) [A3] [H17]: MainActivity launches on the Fire OS 6 API level (phone UI on the default
 * image) and the Send tab shows "Connected to …" (Ph23; 2.1: Home). The suite passes `app.ferry.debug.NET=any` [PR2] (the image's only
 * network is reported as cellular). 2.3 Ph46: Save to phone is offered here, too (2.2: only from Android 10); a tap on the
 * file alone starts nothing. The saving itself: `SaveToPhoneTest`. UiAutomator + app state, no Compose rule
 * (Ph7: the From PC screen refreshes from IO, B50).
 */
@RunWith(AndroidJUnit4::class)
class Api25LaunchTest {
    @Test
    fun launchesAndConnects() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitText("Connected to ") // Ph23: the Send tab's status line
            val c = AppGraph.connection.state.value as ConnectionState.Connected
            Probe.record("api25_launch", "sdk=${Build.VERSION.SDK_INT} connected name=${c.name} network=${AppGraph.network.chosen.value?.kind}")
            assertFalse("phone layout expected", AppGraph.isTv)
            SendHelpers.settle()
            Shots.take("home-connected")

            // Ph27a (adapted): the PC tab is the explorer; PC-A's outbox is its "Ferry outbox" quick link.
            // Ph46 (adapted, design §3.2): the sheet has "Save to phone"; no word of Android 10 any more.
            PhoneNav.tapTab(sc, app.ferry.ui.nav.Tab.Pc)
            SendHelpers.tapUntil("Ferry outbox", By.text("Ferry outbox"), androidx.test.uiautomator.UiSelector().text("Ferry outbox")) {
                PhoneNav.screen(sc) is app.ferry.ui.nav.Screen.PcFolder
            }
            SendHelpers.waitText("report.pdf", 30_000)
            // 2.3 Ph57 (adapted): a tap shows the file, here on Android 7.1, too; it is no download. The sheet is behind ⋮.
            SendHelpers.tap("report.pdf")
            SendHelpers.waitUntil("the PDF is shown", 30_000) { app.ferry.ui.reader.phone.PhoneReaderProbe.ready }
            SendHelpers.settle()
            Shots.take("reader-android7")
            SendHelpers.device.pressBack()
            SendHelpers.waitUntil("the reader closed", 10_000) { app.ferry.ui.reader.phone.PhoneReaderProbe.name == null }
            PhoneNav.openSheet("report.pdf")
            Thread.sleep(2_000)
            Probe.record("api25_downloads", AppGraph.downloads.state.value)
            assertTrue("a download started on API 25", AppGraph.downloads.state.value.isEmpty())
            assertFalse(SendHelpers.device.hasObject(By.text(Probe.context.getString(R.string.download_all))))
            assertTrue("Save to phone on API 25", SendHelpers.device.hasObject(By.text(Probe.context.getString(R.string.pc_save))))
            SendHelpers.settle()
            Shots.take("from-pc-save-android7")
        }
    }
}
