package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.ferry.core.upload.Gps
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite, Ph14 (B2, M4, PS6): the share helper plays a gallery app — it copies the host-pushed DCIM photo
 * (with GPS) into its own files and shares it to Ferry through its **FileProvider** (same name, size, EXIF date).
 * With ACCESS_MEDIA_LOCATION granted (GpsOriginalTest's host step) Ferry must find the MediaStore row by
 * name + size + date (`share.resolve step=3 … candidates=1`), never show the location question, and send the
 * **original**; the host then checks PC-A's copy byte-identical with GPS and the readable line (`check_share_resolved`).
 * The two-candidate case stays in `ShareResolverTest`; the no-permission question stays in `ShareLocationAllowTest`.
 */
@RunWith(AndroidJUnit4::class)
class ShareOriginalTest {
    private val ctx get() = Probe.context
    private val helper = "app.ferry.sharehelper"
    private val name get() = Probe.arg("shareOrigName", "IMG_20250103_140000.jpg")

    @Test
    fun galleryLikeShareSendsTheOriginal() {
        assertTrue("ACCESS_MEDIA_LOCATION granted by the host", SendHelpers.hasLocationPermission())
        LaunchHelpers.cleanPrefs(welcomeDone = true) // manual = PC-A
        SendHelpers.findImage(name) // scanned
        val runs = SendHelpers.finishedRuns()
        Probe.record("helper_gps_share", SendHelpers.shell("am start -W -n $helper/.ShareActivity --es gpsName $name").trim())
        SendHelpers.waitUntil("share.resolve logged", 30_000) { SendHelpers.logged("share.resolve ") }
        val line = AppGraph.ringLog.snapshot().last { it.contains("share.resolve ") }
        Probe.record("share_resolve", line)
        assertTrue("FileProvider authority: $line", line.contains("authority=$helper.files"))
        assertTrue("resolved by name+size+date: $line", line.contains("step=3"))
        assertTrue("one candidate: $line", line.contains("candidates=1"))
        assertTrue("original: $line", line.contains("result=original"))

        SendHelpers.waitTransfer("shared photo sent", 60_000) { SendHelpers.finishedRuns() > runs && it?.phase == Phase.Finished }
        assertFalse("no location question with the permission",
            SendHelpers.device.hasObject(By.text(ctx.getString(R.string.location_without))))
        val s = AppGraph.transfers.state.value!!
        assertEquals(1, s.items.size)
        val row = s.items[0]
        assertEquals(name, row.name)
        assertEquals(ItemStatus.Saved(name, false), row.status)
        val meta = row.meta!!
        Probe.record("share_meta", meta)
        assertTrue("shared + original", meta.shared && meta.original)
        assertEquals(Gps.Yes, meta.gps)
        assertEquals("2025-01-01 12:00:00", meta.taken)
        assertEquals("row text", ctx.getString(R.string.row_original_sent),
            app.ferry.ui.common.TransferWords(ctx.resources).row(row))
        SendHelpers.waitUntil("share activity finished", 15_000) { SendHelpers.logged("share activity destroyed") }
        runCatching { Shots.take("share-original-done") }
    }
}
