package app.ferry

import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.core.HostPort
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.upload.UploadTarget
import app.ferry.media.MediaPick
import app.ferry.media.SendCoordinator
import app.ferry.media.SendRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 Ph52 (rule 0, H230): no delete button below Android 11 (API 25), and on no Android after a send to a phone (PC-P). On
 * Android 11 and later the same photo sent to a PC does have it, so the test would notice if it looked for the wrong thing.
 */
@RunWith(AndroidJUnit4::class)
class NoDeleteButtonTest {
    @After fun tidy() = DeleteHelpers.tidy()

    private fun photo(): Long = Probe.context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf("_id"), "_display_name = ?", arrayOf(SendHelpers.gpsName), null)!!
        .use { check(it.moveToFirst()) { "${SendHelpers.gpsName} isn't in the gallery" }; it.getLong(0) }

    private fun shown(): Boolean {
        SendHelpers.waitText(SendHelpers.doneTitle())
        SendHelpers.settle()
        SendHelpers.clearNodeCache()
        return SendHelpers.device.hasObject(By.text(DeleteHelpers.button))
    }

    @Test fun onlyAfterASendToAPcFromAndroid11On() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch(open = MainActivity.OPEN_TRANSFER).use { sc ->
            SendHelpers.waitConnected()
            val p = runBlocking { SendCoordinator.prepare(Probe.context, SendRequest.Picks(listOf(MediaPick(photo(), false)))) }
            val run = DeleteHelpers.send(sc, p)
            assertEquals("Android ${Build.VERSION.SDK_INT}", Build.VERSION.SDK_INT >= 30, shown())
            Shots.take("delete-button-api${Build.VERSION.SDK_INT}")
            sc.onActivity { AppGraph.transfers.done(run.id) }

            val peer = HostPort.parse(Probe.arg("peerP", "10.0.2.2:18775"))!!
            AppGraph.debugPeers = listOf(peer)
            val again = runBlocking { SendCoordinator.prepare(Probe.context, SendRequest.Picks(listOf(MediaPick(photo(), false)))) }
            DeleteHelpers.send(sc, again, UploadTarget.of(DeviceKey(Probe.arg("peerId", ""), "Test phone"), Device.PHONE))
            assertFalse("after a send to a phone", shown())
        }
    }
}
