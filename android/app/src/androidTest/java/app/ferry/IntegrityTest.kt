package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.SystemClock
import app.ferry.core.device.DeviceKey
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.child
import app.ferry.core.log.EventLog
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.ItemStatus
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryClient
import app.ferry.core.upload.Phase
import app.ferry.core.upload.UploadEngine
import app.ferry.core.upload.UploadItem
import app.ferry.core.upload.UploadTarget
import app.ferry.media.DownloadSinks.Place
import app.ferry.media.MediaPick
import app.ferry.media.SendCoordinator
import app.ferry.media.SendRequest
import app.ferry.media.UploadItemFactory
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.common.TransferWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph21c (S2, design §7.2, PO214): phone → PC sends are hash-verified end to end. Two CI PCs answer the next n good
 * trailers with `422 hash_mismatch` (`--test-flip-hash=<n>`, CI only, CP223/CP237): PC-I1 (n = 1) → the item is
 * sent once more and saved, `verify dir=up result=retry_ok`; PC-I2 (n = 2) → the row says "Couldn't send intact —
 * try again", `verify dir=up result=failed`, and the host check finds nothing in PC-I2's inbox.
 * The photo is `PICK_A1.jpg` (left by `PickerAcrossAlbumsTest`).
 * 2.3 Ph47: the same from phone to phone: the app's own sending side against its own server, over a line that damages files.
 */
@RunWith(AndroidJUnit4::class)
class IntegrityTest {
    private val ctx get() = Probe.context

    private class Sent(val status: ItemStatus, val textSeen: Boolean, val lines: List<String>)

    private fun sendTo(pc: String, shot: String): Sent {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = HostPort.parse(pc)
        val row = SendHelpers.findImage("PICK_A1.jpg")
        val before = AppGraph.events.lastSeq
        LaunchHelpers.launch(open = MainActivity.OPEN_TRANSFER).use {
            SendHelpers.waitConnected()
            // The other test's finished send may still be the published state (same process): wait for THIS one.
            val previous = AppGraph.transfers.state.value
            val p = runBlocking { SendCoordinator.prepare(ctx, SendRequest.Picks(listOf(MediaPick(row.id, false)))) }
            SendCoordinator.start(ctx, if (p.needsLocationChoice.isEmpty()) p else SendCoordinator.withoutLocation(p))
            SendHelpers.waitTransfer("send finished", 90_000) { it != null && it !== previous && it.phase == Phase.Finished }
            val st = AppGraph.transfers.state.value!!
            val item = st.items.single()
            val text = TransferWords(ctx.resources).row(item)
            Probe.record("${shot}_row", "${item.status} \"$text\"")
            val seen = runCatching { SendHelpers.waitText(text.take(20), 10_000) }
                .onFailure { Probe.record("${shot}_text_not_seen", it) }.isSuccess
            SendHelpers.settle()
            Shots.take(shot)
            val lines = AppGraph.events.snapshot()
                .filter { (EventLog.seqOf(it) ?: 0) > before && it.contains(" verify ") && it.contains("dir=up") }
            Probe.record("${shot}_verify_lines", lines)
            return Sent(item.status, seen, lines)
        }
    }

    // ------------------------------------------------------------------ 2.3 Ph47: phone → phone (rule 0, clauses 1 to 5)

    private val stamp = "it" + System.currentTimeMillis() % 10_000_000

    @After fun tidy() {
        AppGraph.debugPeers = emptyList()
        PublicFolders.list(Place.Pictures).filter { it.name.contains(stamp) }.forEach { it.delete() }
    }

    private class Run(val status: ItemStatus, val events: List<String>)

    /** The sending side of a phone as it is (`UploadEngine`, `FerryClient`), for the photo [photo] under the name [name]. */
    private fun send(api: FerryApi, to: DeviceKey, photo: String, name: String): Run = runBlocking {
        val p = SendCoordinator.prepare(ctx, SendRequest.Picks(listOf(MediaPick(SendHelpers.findImage(photo).id, false)))).items.single()
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val e = UploadEngine(scope, { api }, { api }, SystemClock, target = UploadTarget.of(to, "phone"),
                event = { n, kv -> events += n + kv.joinToString("") { " ${it.first}=${it.second}" } })
            e.add(listOf(UploadItem(p.id, UploadItemFactory(ctx) { 0L }.sourceFor(p), name, p.size, p.mtimeMs, p.original, meta = p.meta?.copy(batch = "abab;1;1"))))
            withTimeout(60_000) { e.awaitFinished() }
            Run(e.state.value.items.single().status, events.toList()).also { Probe.record("phone_to_phone", "$name ${it.status} ${it.events}") }
        } finally {
            scope.cancel()
        }
    }

    private fun toThisPhone(port: Int) = FerryClient(AppGraph.network.httpClient(), HostPort("127.0.0.1", port), to = AppGraph.prefs.deviceId)
    private val self get() = DeviceKey(AppGraph.prefs.deviceId, "")
    private fun arrived() = PublicFolders.list(Place.Pictures).filter { it.name.contains(stamp) || it.pending }

    @Test
    fun phoneToPhoneAFlippedByteIsSentAgain() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        ShareClient.launch().use {
            ShareClient.Relay(ShareClient.port!!, flips = 1).use { line ->
                val r = send(toThisPhone(line.port), self, "PICK_A1.jpg", "$stamp a.jpg")
                assertTrue("${r.status}", r.status is ItemStatus.Saved)
                assertTrue("${r.events}", r.events.any { it.contains("result=mismatch") } && r.events.any { it.contains("result=retry_ok") })
                assertEquals(listOf("$stamp a.jpg"), arrived().map { it.name })
                val original = ctx.contentResolver.openInputStream(SendHelpers.findImage("PICK_A1.jpg").uri)!!.use { it.readBytes() }
                assertEquals(Probe.sha256(original), Probe.sha256(arrived().single().bytes()))

                line.flips = 2
                val twice = send(toThisPhone(line.port), self, "PICK_A1.jpg", "$stamp b.jpg")
                assertEquals(ItemStatus.Failed(FailReason.NotIntact), twice.status)
                assertEquals("nothing of it is kept", listOf("$stamp a.jpg"), arrived().map { it.name })
            }
        }
        ShareClient.waitOff()
    }

    /** 2.3 Ph53 (rule 0, clause 1): the same to a TV (this phone plays one, as in the cast tests). */
    @Test
    fun phoneToTvAFlippedByteIsSentAgain() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val dir = app.ferry.core.cast.ReceivedFiles.dir(ctx.filesDir)
        dir.deleteRecursively()
        CastHelpers.launchLoopback().use {
            SendHelpers.waitUntil("the TV answers", 15_000) { app.ferry.ui.tv.CastReceiverHost.listening }
            try {
                ShareClient.Relay(app.ferry.ui.tv.CastReceiverHost.PORT, flips = 1).use { line ->
                    val r = send(toThisPhone(line.port), self, "PICK_A1.jpg", "$stamp tv.jpg")
                    assertTrue("${r.status}", (r.status as? ItemStatus.Saved)?.verified == true)
                    assertTrue("${r.events}", r.events.any { it.contains("result=mismatch") } && r.events.any { it.contains("result=retry_ok") })
                    val original = ctx.contentResolver.openInputStream(SendHelpers.findImage("PICK_A1.jpg").uri)!!.use { it.readBytes() }
                    assertEquals(Probe.sha256(original), Probe.sha256(dir.listFiles()!!.single().readBytes()))
                    line.flips = 2
                    assertEquals(ItemStatus.Failed(FailReason.NotIntact), send(toThisPhone(line.port), self, "PICK_A1.jpg", "$stamp tv2.jpg").status)
                    assertEquals("nothing of it is kept", listOf("$stamp tv.jpg"), dir.list()!!.toList())
                }
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun aPhotoWithLocationGoesFromPhoneToPhoneByteForByte() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val sha = Probe.arg("gpsSha", "")
        ShareClient.launch().use {
            val api = toThisPhone(ShareClient.port!!)
            // looked at and loaded by another device
            val all = FsLoc("photos", listOf("all"))
            val list = runBlocking { api.fsList(all, FsSort.Date, 0) }
            assertEquals("no note: the location is inside", null, list.note)
            val entries = list.entries.toMutableList() // every page: on a second attempt the emulator still has the 1,500 photos of a later class
            while (entries.size < list.total && entries.none { it.name == SendHelpers.gpsName }) {
                val more = runBlocking { api.fsList(all, FsSort.Date, entries.size) }.entries
                if (more.isEmpty()) break
                entries += more
            }
            val at = all.child(entries.first { it.name == SendHelpers.gpsName })
            val loaded = AppGraph.httpClient().newCall(okhttp3.Request.Builder().url(api.absoluteUrl(api.fsFileUrl(at))).build()).execute().use { it.body!!.bytes() }
            assertEquals(sha, Probe.sha256(loaded))
            assertEquals(sha, runBlocking { api.fsHash(at, 30_000) }!!.sha256)
            // and sent
            val r = send(api, self, SendHelpers.gpsName, "$stamp gps.jpg")
            assertTrue("${r.status}", r.status is ItemStatus.Saved)
            val e = arrived().single()
            assertEquals("$stamp gps.jpg", e.name)
            assertEquals("the same bytes, so the same location", sha, Probe.sha256(e.bytes()))
            assertEquals("and the same date", SendHelpers.findImage(SendHelpers.gpsName).dateModifiedS, e.dateS)
        }
        ShareClient.waitOff()
    }

    /** To the CI's other phone (PC-P), found by its id; the host counts what arrived there (`check_peer_got 2`). */
    @Test
    fun toAnotherPhone() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        ShareClient.launch().use {
            AppGraph.debugPeers = listOf(HostPort.parse(Probe.arg("peerP", "10.0.2.2:18775"))!!)
            val key = DeviceKey(Probe.arg("peerId", ""), "")
            val there = checkNotNull(runBlocking { AppGraph.devices.find(key) }) { "PC-P isn't found" }
            assertEquals("phone", there.info.deviceType)
            for (n in listOf("PICK_A1.jpg", "PICK_A2.jpg")) {
                val r = send(there.api, there.key, n, "$stamp $n")
                assertTrue("${r.status}", (r.status as ItemStatus.Saved).verified)
            }
        }
    }

    @Test
    fun oneMismatchIsSentAgainAndSaved() {
        val sent = sendTo(Probe.arg("pcI1", "10.0.2.2:18772"), "integrity-retry-ok")
        assertTrue("saved after one retry: ${sent.status}", sent.status is ItemStatus.Saved)
        val lines = sent.lines
        assertTrue("mismatch logged: $lines", lines.any { it.contains("result=mismatch") })
        assertTrue("retry_ok logged: $lines", lines.any { it.contains("result=retry_ok") })
    }

    @Test
    fun twoMismatchesFailTheRowAndKeepNothing() {
        val sent = sendTo(Probe.arg("pcI2", "10.0.2.2:18773"), "integrity-failed")
        assertEquals(ItemStatus.Failed(FailReason.NotIntact), sent.status)
        assertEquals("Couldn't send intact — try again", ctx.getString(R.string.row_failed_intact))
        assertTrue("the row text is on screen", sent.textSeen)
        val lines = sent.lines
        assertEquals("two mismatches: $lines", 2, lines.count { it.contains("result=mismatch") })
        assertTrue("failed logged: $lines", lines.any { it.contains("result=failed") })
    }
}
