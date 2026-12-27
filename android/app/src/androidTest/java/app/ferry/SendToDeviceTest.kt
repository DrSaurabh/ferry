package app.ferry

import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.core.HostPort
import app.ferry.core.device.Device
import app.ferry.core.model.CheckFile
import app.ferry.core.net.FerryClient
import app.ferry.core.net.FerryHttp
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.core.upload.StopReason
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.share.ShareReceiverActivity
import app.ferry.ui.phone.send.SendToProbe
import app.ferry.ui.phone.send.SendToViewModel
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.ByteArrayOutputStream

/**
 * 2.3 Ph50 (rule 0, clause 2; B1, B7; design §1.5, §2.5): **Send to**, with PC-A (the chosen PC), PC-B and PC-P (the CI's phone),
 * which all have one and the same name. PC-P closes after 5 of the 12 files and is open again 40 s later (host step
 * `peer_close_then_open 5 40`); the host counts afterwards that exactly the 12 files are there (`check_peer_got 12`), so a
 * file of the other sends that got there would be noticed, too.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SendToDeviceTest {
    private val ctx get() = Probe.context
    private val pcA = HostPort.parse(Probe.pc)!!
    private val pcB = HostPort.parse(SendHelpers.pcB)!!
    private val peer = HostPort.parse(Probe.arg("peerP", "10.0.2.2:18775"))!!
    private val peerId = Probe.arg("peerId", "")
    private val stamp = "to" + System.currentTimeMillis() % 10_000_000
    private val made = mutableListOf<Uri>()

    @After fun tidy() {
        AppGraph.debugPeers = emptyList()
        AppGraph.debugWaitLimitMs = 0
        made.forEach { u -> runCatching { ctx.contentResolver.delete(u, null, null) } }
    }

    private class Photo(val name: String, val id: Long, val uri: Uri, val bytes: ByteArray)

    private fun photo(i: Int): Photo {
        val name = "$stamp %02d.jpg".format(i)
        val bytes = ByteArrayOutputStream().also { o ->
            Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff203040.toInt() + i * 0x050709) }.compress(Bitmap.CompressFormat.JPEG, 90, o)
        }.toByteArray()
        val cr = ctx.contentResolver
        val u = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put("_display_name", name); put("mime_type", "image/jpeg"); put("relative_path", "Pictures/$stamp"); put("is_pending", 1)
        })!!.also { made += it }
        cr.openOutputStream(u)!!.use { it.write(bytes) }
        cr.update(u, ContentValues().apply { put("is_pending", 0) }, null, null)
        return Photo(name, ContentUris.parseId(u), u, bytes)
    }

    private fun conn() = AppGraph.connection.state.value as ConnectionState.Connected
    private fun vm(sc: ActivityScenario<MainActivity>): SendToViewModel {
        var v: SendToViewModel? = null
        sc.onActivity { v = ViewModelProvider(it)[SendToViewModel::class.java] }
        return v!!
    }

    /** Asked with name, size and date, as Ferry does: without the date a PC never says "already there". */
    private fun has(pc: HostPort, p: Photo): String? = runBlocking {
        val mtimeMs = ctx.contentResolver.query(p.uri, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)!!.use { c -> check(c.moveToFirst()); c.getLong(0) * 1000 }
        check(mtimeMs > 0) { "no date: the question would mean nothing" }
        FerryClient(FerryHttp.newClient(null, "CI check"), pc).checkBatch(listOf(CheckFile(p.name, p.bytes.size.toLong(), mtimeMs))).results.single().duplicate
    }

    private fun chipText() = SendHelpers.device.findObjects(By.textStartsWith(ctx.getString(R.string.dest_chip, ""))).firstNotNullOfOrNull { runCatching { it.text }.getOrNull() }

    private fun openSheet(vararg wanted: HostPort) {
        val chip = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(ctx.getString(R.string.dest_chip, "")) + ".* ▾")
        SendHelpers.tapUntil("To: … ▾", By.text(chip), UiSelector().textMatches(chip.pattern())) { SendToProbe.open }
        SendHelpers.waitUntil("the devices are listed", 40_000) { SendToProbe.rows.map { it.address }.containsAll(wanted.toList()) }
        SendHelpers.settle()
    }

    /** Taps the row of [at]; rows with the same words are told apart by their place, as a person does. */
    private fun tapRow(at: HostPort) {
        repeat(5) {
            val rows = SendToProbe.rows
            val names = SendToProbe.names
            val i = rows.indexOfFirst { it.address == at }
            val nth = names.take(i).count { it == names[i] }
            SendHelpers.clearNodeCache()
            val b = SendHelpers.device.findObjects(By.text(names[i])).mapNotNull { o -> runCatching { o.visibleBounds }.getOrNull() }.sortedBy { it.centerY() }.getOrNull(nth)
            if (b != null) SendHelpers.device.click(b.centerX(), b.centerY())
            val end = System.currentTimeMillis() + 4_000
            while (System.currentTimeMillis() < end) {
                if (!SendToProbe.open) return
                Thread.sleep(100)
            }
        }
        throw AssertionError("tapping the row of $at had no effect: ${SendToProbe.names}")
    }

    private fun pickAll(sc: ActivityScenario<MainActivity>, photos: List<Photo>) {
        val p = PhoneNav.picker(sc)
        SendHelpers.waitUntil("the new photos are in the grid", 30_000) { photos.all { it.id in p.library.value.byId } }
        sc.onActivity { p.selectAll(photos.map { it.id }, true, "test") }
        PhoneNav.waitSelection(sc, *photos.map { it.name }.toTypedArray())
    }

    @Test fun aPhoneAsTargetClosesInBetweenAndSharesStillGoToThePc() {
        val photos = (1..12).map(::photo)
        val shared = photo(20)
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.debugWaitLimitMs = 8_000
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            val a = conn().key
            AppGraph.debugPeers = listOf(pcB, peer)

            // ---- the sheet: PC-A first and ticked; the others, though they all have one name
            openSheet(pcB, peer)
            Shots.take("send-to")
            val rows = SendToProbe.rows
            Probe.record("send_to_rows", rows.map { "${it.type} ${it.address}" } + SendToProbe.names)
            assertEquals(pcA, rows[0].address)
            assertEquals("one tick", 0, SendToProbe.ticked)
            assertEquals("each device once", rows.size, rows.map { it.key.key }.toSet().size)
            assertEquals("two PCs of one name are two rows", 2, rows.count { it.type == Device.PC && it.key.name == a.name && it.address in listOf(pcA, pcB) })
            assertEquals(Device.PHONE to peerId, rows.first { it.address == peer }.let { it.type to it.key.id })
            SendHelpers.waitText(ctx.getString(R.string.send_to_phone))
            SendHelpers.waitText(ctx.getString(R.string.send_to_folder))
            SendHelpers.device.pressBack()
            SendHelpers.waitUntil("Back closes it", 10_000) { !SendToProbe.open }
            assertNull("and changes nothing", vm(sc).device.value)

            // ---- PC-P is the target: chip and button name it, the default PC stays
            openSheet(pcB, peer)
            tapRow(peer)
            val to = vm(sc)
            SendHelpers.waitUntil("the phone is chosen", 5_000) { to.device.value?.key?.id == peerId }
            assertTrue(SendHelpers.logged("device event=chosen id=${peerId.take(4)} type=phone"))
            SendHelpers.waitUntil("the chip names it", 10_000) { SendHelpers.clearNodeCache(); chipText()?.contains(ctx.getString(R.string.dest_inbox)) == false }
            assertEquals("the default PC stays", a.id, AppGraph.prefs.chosenId)
            pickAll(sc, photos)
            SendHelpers.settle()
            Shots.take("send-to-phone-button")

            // ---- away for more than 30 minutes with photos picked: still the phone
            sc.onActivity { to.left(0); to.back(31 * 60_000L) }
            assertEquals("never while photos are picked", peerId, to.device.value?.key?.id)

            val button = By.textStartsWith(ctx.getString(R.string.picker_send_n, 12) + " ")
            SendHelpers.waitUntil("Send 12 to …", 10_000) { SendHelpers.hasFresh(button) } // B400: stale node cache
            val n = SendHelpers.device.findObjects(button).firstOrNull()
            Probe.record("send_button", n?.text)
            val runs = SendHelpers.finishedRuns()
            val label = checkNotNull(n) { "Send 12 to … isn't there" }.text
            SendHelpers.tapUntil("Send 12 to …", By.text(label), UiSelector().text(label)) { AppGraph.transfers.state.value?.items?.size == 12 }
            SendHelpers.waitUntil("the picks are gone, so the PC is the target again", 10_000) { to.device.value == null }

            // ---- it closes after five: the run waits for it and ends honestly; nothing goes to the PC instead
            SendHelpers.waitTransfer("closed in between", 90_000) { SendHelpers.finishedRuns() > runs && it?.phase == Phase.Finished }
            val s = AppGraph.transfers.state.value!!
            assertEquals(StopReason.Closed, s.summary!!.stop)
            val there = s.items.count { it.status is ItemStatus.Saved }
            assertTrue("$there of 12", there in 5..6)
            SendHelpers.waitText(ctx.getString(R.string.device_gave_up_closed, s.pcName, there, 12))
            SendHelpers.settle()
            Shots.take("transfer-phone-closed")

            // ---- meanwhile another app shares a photo: it goes to the chosen PC
            val runs2 = SendHelpers.finishedRuns()
            ctx.startActivity(Intent(Intent.ACTION_SEND).setClass(ctx, ShareReceiverActivity::class.java).setType("image/jpeg")
                .putExtra(Intent.EXTRA_STREAM, shared.uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            SendHelpers.waitUntil("the shared photo is sent", 60_000) { SendHelpers.finishedRuns() > runs2 }
            assertEquals(shared.name, has(pcA, shared))

            // ---- open again: Retry sends the rest there, whatever was sent since
            SendHelpers.waitUntil("PC-P is open again", 120_000) {
                runCatching { Probe.http.newCall(Request.Builder().url("http://$peer/api/v1/info").build()).execute().use { it.code == 200 } }.getOrDefault(false)
            }
            val run = AppGraph.transfers.runs.value.single { it.target.key.id == peerId }.id
            sc.onActivity { app.ferry.media.SendCoordinator.retry(it, run) }
            SendHelpers.waitUntil("all 12 are there", 90_000) {
                AppGraph.transfers.runs.value.single { it.id == run }.engine!!.let { e -> e.phase == Phase.Finished && e.items.all { it.status is ItemStatus.Saved } }
            }
            assertTrue("verified", AppGraph.transfers.runs.value.single { it.id == run }.engine!!.items.all { (it.status as ItemStatus.Saved).verified })
            for (p in photos) {
                assertNull("${p.name} on PC-A", has(pcA, p))
                assertNull("${p.name} on PC-B", has(pcB, p))
            }
            assertEquals("the chosen PC is still the same", a.id, AppGraph.prefs.chosenId)
        }
    }

    /** A PC that is picked is the default from now on, and a send right after the tap goes there, not to the one before. */
    @Test fun bAnotherPcOfTheSameNameIsPicked() {
        val p = photo(30)
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitSend(sc)
            val a = conn().key
            AppGraph.debugPeers = listOf(pcB)
            pickAll(sc, listOf(p))
            openSheet(pcB)
            val b = SendToProbe.rows.first { it.address == pcB }.key
            assertEquals(a.name, b.name)
            assertNotEquals(a.id, b.id)
            val runs = SendHelpers.finishedRuns()
            tapRow(pcB)
            assertEquals("the default from now on", b.id, AppGraph.prefs.chosenId)
            PhoneNav.tapPickerSend()
            SendHelpers.waitUntil("sent", 60_000) { SendHelpers.finishedRuns() > runs }
            assertEquals(p.name, has(pcB, p))
            assertNull("nothing at the PC before", has(pcA, p))
            SendHelpers.waitUntil("connected to it", 30_000) { (AppGraph.connection.state.value as? ConnectionState.Connected)?.key?.id == b.id }
            assertFalse(AppGraph.transfers.busy)

            // ---- a phone is the target for this use of Ferry only
            val to = vm(sc)
            sc.onActivity {
                to.choose(Device(app.ferry.core.device.DeviceKey(peerId, "Mia's phone"), Device.PHONE, peer.host, peer.port, "2.3.1", listOf("upload")))
                to.left(0); to.back(30 * 60_000L)
            }
            assertEquals(peerId, to.device.value?.key?.id)
            sc.onActivity { to.left(0); to.back(30 * 60_000L + 1) }
            assertNull("the PC again", to.device.value)
        }
    }
}
