package app.ferry

import android.app.Notification
import android.app.NotificationManager
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.FerryJson
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsRoots
import app.ferry.core.model.PcInfo
import app.ferry.media.DownloadSinks.Place
import app.ferry.probe.Probe
import app.ferry.service.Notifications
import app.ferry.service.TransferService
import app.ferry.share.ShareLifecycle
import app.ferry.share.ShareState
import app.ferry.ui.tv.KeepScreenOn
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * 2.3 Ph47 (B3 to B5, design §3.1): the phone answers other devices while Ferry is open. The first test is the host's: its real
 * PC client looks through all photos and fetches them (suite step `peer_browse`, judged by `peer_done`). The others play the
 * other device themselves.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class PhoneShareTest {
    private val stamp = "ps" + System.currentTimeMillis() % 10_000_000
    private val rule get() = AppGraph.share.rule

    @After fun tidy() {
        ShareClient.waitOff()
        rule.lastMs = app.ferry.core.Limits23.CLOSING_LAST_MS
        rule.screenMs = app.ferry.core.Limits23.SCREEN_ON_MS
        Place.values().forEach { p -> PublicFolders.list(p).filter { it.name.contains(stamp) }.forEach { it.delete() } }
    }

    private fun mine(p: Place) = PublicFolders.list(p).filter { it.name.contains(stamp) || it.pending }

    /** Every photo and film as the gallery has it, with its bytes. */
    private fun photos(): Map<String, String> {
        val out = HashMap<String, String>()
        val cr = Probe.context.contentResolver
        for (base in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            cr.query(base, arrayOf("_id", "_display_name", "_size", "date_modified"), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val uri = android.content.ContentUris.withAppendedId(base, c.getLong(0))
                    val sha = try {
                        cr.openInputStream(uri)!!.use { app.ferry.core.files.FreeNames.sha256(it) }
                    } catch (e: java.io.FileNotFoundException) {
                        throw AssertionError("an earlier class left a row without a file in the gallery: ${c.getString(1)}", e)
                    }
                    out["$uri"] = "${c.getString(1)} ${c.getLong(2)} ${c.getLong(3)} $sha"
                }
            }
        }
        return out
    }

    private fun notification(id: Int): Notification? =
        Probe.context.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.id == id }?.notification

    private fun title(id: Int) = notification(id)?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun assertNobodyAnswers() {
        try {
            fail("still answering: " + ShareClient.get("info"))
        } catch (e: IOException) {
            // as it should be
        }
    }

    @Test fun a_aPcLooksThroughThePhotos() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val before = photos()
        assertTrue("the suite has put photos here", before.isNotEmpty())
        ShareClient.launch().use { sc ->
            assertEquals(ShareState.Open(8766), AppGraph.share.state.value)
            SendHelpers.waitUntil("the PC looks", 200_000) { !rule.quietFor(1_000) }
            SendHelpers.waitUntil("the PC has seen it all", 300_000) { rule.quietFor(8_000) }
            assertEquals("looking and loading changes nothing (rule 0, clause 11)", before, photos())

            // the phone's own answers, also through its address in the network
            val info = FerryJson.decodeFromString(PcInfo.serializer(), ShareClient.get("info").body)
            Probe.record("share_info", "$info".replace(info.id!!, info.id!!.take(4)))
            assertEquals(listOf("fs", "upload", "sha256_trailer"), info.capabilities)
            assertEquals("phone", info.deviceType)
            assertEquals(AppGraph.prefs.deviceId, info.id)
            assertTrue(info.freeBytes!! > 0)
            AppGraph.network.chosen.value?.ipv4?.hostAddress?.let { own -> assertEquals(200, ShareClient.get("info", own).code) }
            val roots = FerryJson.decodeFromString(FsRoots.serializer(), ShareClient.get("fs/roots").body)
            assertEquals("only what works is offered", listOf("photos", "downloads"), roots.roots.map { it.id })

            // H242: the screen stays on while somebody uses the phone, and not longer
            val on = AtomicReference<Boolean>()
            fun flag(): Boolean { sc.onActivity { on.set(KeepScreenOn.isOn(it)) }; return on.get() }
            SendHelpers.waitUntil("the screen is kept on", 5_000) { flag() }
            rule.screenMs = 3_000
            SendHelpers.waitUntil("and may go off again", 10_000) { !flag() }
            ShareClient.get("info")
            Thread.sleep(2_000)
            assertFalse("info doesn't count", flag())
            assertTrue(FerryJson.decodeFromString(FsListing.serializer(), ShareClient.get("fs/list?root=photos").body).total > 0)
            SendHelpers.waitUntil("on again", 3_000) { flag() }
            SendHelpers.waitUntil("off again", 10_000) { !flag() }
        }
    }

    @Test fun b_whatRunsMayFinishNewWorkIsRefused() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        rule.lastMs = 8_000
        val big = Random(1).nextBytes(2_000_000)
        val small = Random(2).nextBytes(30_000)
        val slow = AtomicReference<Any>()
        ShareClient.launch().use {
            val t = thread { slow.set(runCatching { ShareClient.send("$stamp big.bin", big, "aaaa;1;2", slowMs = 500) }.getOrElse { e -> e }) }
            SendHelpers.waitUntil("the service runs", 10_000) { TransferService.alive }
            SendHelpers.device.pressHome()
            SendHelpers.waitUntil("closing", 20_000) { AppGraph.share.state.value == ShareState.Closing }
            assertTrue("the slow file is still on its way", t.isAlive)
            assertTrue("the service holds on to it", TransferService.alive)
            SendHelpers.waitUntil("its notification", 5_000) { title(Notifications.ID_PROGRESS)?.startsWith("Receiving from Mia's phone") == true }
            for (a in listOf(ShareClient.get("fs/list?root=photos"), ShareClient.send("$stamp new.bin", small, "bbbb;1;1"))) {
                assertEquals("$a", 503, a.code)
                assertTrue("$a", a.body.contains("\"closed\""))
            }
            assertEquals("the same batch goes on", 200, ShareClient.send("$stamp small.bin", small, "aaaa;2;2").code)
            t.join(60_000)
            Probe.record("share_slow_file", slow.get())
            assertEquals("${slow.get()}", 200, (slow.get() as ShareClient.Answer).code)
            SendHelpers.waitUntil("what arrived is told", 10_000) { title(Notifications.ID_RECEIVED) == "2 files from Mia's phone" }
            SendHelpers.waitUntil("closed", 30_000) { AppGraph.share.state.value == ShareState.Off }
            assertNobodyAnswers()
            SendHelpers.waitUntil("the service has ended", 20_000) { !TransferService.alive }
        }
        val got = mine(Place.Downloads).associate { it.name to it.bytes() }
        assertEquals(setOf("$stamp big.bin", "$stamp small.bin"), got.keys)
        assertArrayEquals(big, got["$stamp big.bin"])
        assertArrayEquals(small, got["$stamp small.bin"])
        assertFalse("nothing half", mine(Place.Downloads).any { it.pending })
        assertTrue(SendHelpers.logged("peer.serve event=closed why=left in_use=yes"))
        assertTrue(SendHelpers.logged("peer.serve event=finish n=2"))
        assertTrue(SendHelpers.logged("recv event=done from=phone n=2"))
        ShareClient.launch().use {
            assertEquals("open again", 200, ShareClient.get("fs/list?root=photos").code)
            assertEquals("the bar says it now", null, title(Notifications.ID_RECEIVED))
            assertEquals(ShareLifecycle.Phase.Open, rule.step())
        }
    }

    @Test fun c_nothingBeforeTheFirstSetup() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        LaunchHelpers.launch().use {
            Thread.sleep(3_000)
            assertEquals(ShareState.Off, AppGraph.share.state.value)
            assertNobodyAnswers()
        }
    }

    @Test fun d_aCutConnectionLeavesNothing() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        ShareClient.launch().use {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", 8766), 5_000)
                s.getOutputStream().apply {
                    write(("POST /api/v1/upload?name=$stamp%20cut.jpg&size=500000 HTTP/1.1\r\nHost: 127.0.0.1:8766\r\nContent-Length: 500064\r\n" +
                        "X-Ferry-Sha256: trailer\r\nX-Ferry-Batch: cccc;1;1\r\n\r\n").toByteArray())
                    write(ByteArray(200_000))
                    flush()
                }
                SendHelpers.waitUntil("it arrives", 10_000) { AppGraph.share.notices.value.any { it.receiving } }
            }
            SendHelpers.waitUntil("the cut is noticed", 15_000) { SendHelpers.logged("recv event=failed from=unknown reason=cut") }
            SendHelpers.waitUntil("nothing is told", 20_000) { AppGraph.share.notices.value.isEmpty() }
            assertEquals(emptyList<String>(), mine(Place.Pictures).map { it.name })
            if (android.os.Build.VERSION.SDK_INT < 29) assertEquals(emptyList<String>(), PublicFolders.arriving())
        }
    }
}
