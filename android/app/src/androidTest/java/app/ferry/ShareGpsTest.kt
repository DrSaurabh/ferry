package app.ferry

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.upload.Gps
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.share.ShareReceiverActivity
import app.ferry.ui.common.TransferWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite, 2.2 Ph24b (B11, design §6.1 + M217, requirements §9 "new CI check"): a geotagged photo (shell-made,
 * scanned into MediaStore, so Ferry is not its owner and only gets the original with ACCESS_MEDIA_LOCATION) is shared
 * to Ferry as `content://media/external_primary/file/<id>` — the vivo Gallery shape. The test builds that URI
 * itself (B240: a FileProvider-only helper can't hand out a MediaStore URI) and starts the real
 * `ShareReceiverActivity` with it. Ferry must resolve it on the `external_primary` volume to the typed image URI,
 * open it with require-original and send it with `gps=yes`; the host then checks PC-A's copy byte-identical (GPS
 * equal to the fixture's) and the readable line "GPS yes (phone: yes)" (`check_share_gps`).
 */
@RunWith(AndroidJUnit4::class)
class ShareGpsTest {
    private val ctx get() = Probe.context
    private val name get() = Probe.arg("shareFileName", "IMG_20250104_150000.jpg")
    private fun resolves() = AppGraph.ringLog.snapshot().filter { it.contains(" share.resolve ") }

    @Test
    fun externalPrimaryFileShareKeepsGps() {
        assertTrue("ACCESS_MEDIA_LOCATION granted by the host", SendHelpers.hasLocationPermission())
        LaunchHelpers.cleanPrefs(welcomeDone = true) // manual = PC-A
        val row = SendHelpers.findImage(name)
        val shared = Uri.parse("content://media/external_primary/file/${row.id}")
        Probe.record("share_gps_owner", row.owner ?: "none")
        val runs = SendHelpers.finishedRuns()
        val before = resolves().size

        ctx.startActivity(
            Intent(Intent.ACTION_SEND).setClass(ctx, ShareReceiverActivity::class.java).setType("image/jpeg")
                .putExtra(Intent.EXTRA_STREAM, shared).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        SendHelpers.waitUntil("share.resolve logged", 30_000) { resolves().size > before }
        val line = resolves().last()
        Probe.record("share_gps_resolve", line)
        assertTrue("Files-table shape logged: $line", line.contains("uri_shape=/external_primary/file/#"))
        assertTrue("resolved on its own volume (step 1): $line", line.contains("step=1 "))
        assertTrue("typed image URI: $line", line.contains("typed=image"))
        assertTrue("require-original opened: $line", line.contains("require_original=ok"))
        assertTrue("the original: $line", line.contains("result=original "))
        assertTrue("GPS kept: $line", line.contains("gps=yes"))

        SendHelpers.waitTransfer("shared photo sent", 60_000) { SendHelpers.finishedRuns() > runs && it?.phase == Phase.Finished }
        val s = AppGraph.transfers.state.value!!
        assertEquals(1, s.items.size)
        val item = s.items[0]
        assertEquals(name, item.name)
        assertEquals(ItemStatus.Saved(name, false), item.status)
        val meta = item.meta!!
        Probe.record("share_gps_meta", meta)
        assertTrue("shared + original", meta.shared && meta.original)
        assertEquals("the phone's word, and the PC's answer did not lower it", Gps.Yes, meta.gps)
        assertEquals(0, s.summary!!.savedWithoutLocation)
        assertEquals("row text", ctx.getString(R.string.row_original_sent), TransferWords(ctx.resources).row(item))
        runCatching { Shots.take("share-gps-done") }
    }
}
