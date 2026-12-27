package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.cast.ReceivedFiles
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.Summary
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.overlay.OverlayHost
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvSend
import app.ferry.ui.tv.TvSendProbe
import app.ferry.ui.tv.TvSendWords
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * 2.3 Ph54 (B6, design §4.3, rule 0 clauses 1 and 2): Menu › **Send this file to…** on a card of From other devices sends the TV's copy
 * to exactly the device that was picked, checked there, and keeps its own; a device that isn't at its address gets nothing, and neither
 * does the one that answers there. The host counts afterwards: exactly one file is at PC-P.
 */
@RunWith(AndroidJUnit4::class)
class TvSendTest {
    private val ctx get() = Probe.context
    private val peer = HostPort.parse(Probe.arg("peerP", "10.0.2.2:18775"))!!
    private val dir get() = ReceivedFiles.dir(ctx.filesDir)
    private val bytes = Random(54).nextBytes(3_000_000)

    @Before fun ready() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        dir.deleteRecursively()
        TvHelpers.leaveTouchMode()
    }

    @After fun tidy() {
        AppGraph.debugPeers = emptyList()
        TvSend.waitMs = 60_000
        dir.deleteRecursively()
    }

    @Test fun aCopyGoesToTheDeviceThatWasPicked() {
        AppGraph.debugPeers = listOf(peer)
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            SendHelpers.waitUntil("the TV answers", 15_000) { CastReceiverHost.listening }
            val t = TvHelpers(sc)
            val phone = PhoneRemote(t)
            val pc = AppGraph.connection.state.value as ConnectionState.Connected
            t.waitFocus("a card focused", 20_000) { t.current != null }
            phone.key("menu")
            SendHelpers.waitUntil("menu", 5_000) { TvMenu.open.value != null }
            assertFalse("only on a file", "send_file" in TvMenu.openItems)
            phone.key("back")
            assertEquals(200, ShareClient.send("holiday 54.jpg", bytes, "ee;1;1").code)
            SendHelpers.waitUntil("PC-P is known", 40_000) { AppGraph.devices.list.value.any { it.address == peer } }
            t.downToRow("phones")
            SendHelpers.waitText(ctx.getString(R.string.tv_send_hint))
            Thread.sleep(6_000) // the bar "From …" has gone

            // ---- the list: the PC in use first, with the focus; Back changes nothing
            fun open() {
                phone.key("menu")
                SendHelpers.waitUntil("menu", 5_000) { TvMenu.open.value != null }
                assertEquals("send_file", TvMenu.openItems.first())
                phone.key("ok")
                SendHelpers.waitUntil("the devices", 15_000) { phone.top() == "tv_send" && TvSendProbe.rows.any { it.address == peer } && TvSendProbe.focused == pc.key.key }
            }
            open()
            SendHelpers.settle()
            Shots.take("tv-send-to")
            phone.key("back")
            SendHelpers.waitUntil("closed", 5_000) { phone.top() == null && TvSend.choosing.value == null }
            assertFalse(TvSend.running)
            t.waitFocus("the card has the focus again") { t.title == "holiday 54.jpg" }

            // ---- to the phone
            open()
            val at = TvSendProbe.rows.indexOfFirst { it.address == peer }
            repeat(at) { phone.key("down") }
            assertEquals(TvSendProbe.rows[at].key.key, TvSendProbe.focused)
            phone.key("ok")
            val saved = ctx.getString(R.string.row_saved_on, "Test phone")
            SendHelpers.waitUntil("sent (${TvSend.bar.value?.result})", 60_000) { TvSend.bar.value?.result != null }
            assertEquals(saved, TvSend.bar.value!!.result)
            SendHelpers.waitText(saved, 4_000)
            Shots.take("tv-sent")
            assertTrue("the other device compared the checksum", SendHelpers.logged("verify dir=up result=ok"))
            assertEquals("the TV keeps its copy", Probe.sha256(bytes), Probe.sha256(File(dir, "holiday 54.jpg").readBytes()))
            t.waitFocus("the card has the focus again") { t.title == "holiday 54.jpg" }
            SendHelpers.waitUntil("the line goes by itself", 15_000) { TvSend.bar.value == null }

            // ---- rule 0: another device answers where Mia's phone was: nothing is sent, and it says so
            TvSend.waitMs = 4_000
            val mia = Device(DeviceKey("abcdefabcdefabcd", "Mia's phone"), Device.PHONE, peer.host, peer.port, "2.3.0", listOf("fs", "upload"))
            sc.onActivity { TvSend.send(File(dir, "holiday 54.jpg"), mia, "Mia's phone") }
            SendHelpers.waitUntil("not sent (${TvSend.bar.value?.result})", 60_000) { TvSend.bar.value?.result != null }
            assertEquals(ctx.getString(R.string.look_gone, "Mia's phone"), TvSend.bar.value!!.result)
            assertTrue(TvSend.bar.value!!.failed)
            SendHelpers.settle()
            Shots.take("tv-send-gone")
            assertEquals(null, OverlayHost.topName)
        }
    }

    @Test fun everyEndSaysWhatHappened() {
        fun words(st: ItemStatus, type: String = Device.PHONE, noDate: Int = 0) =
            TvSendWords.end(ctx.resources, st, Summary(0, 0, 0, 0, 0, 0, 0, null, savedWithoutDate = noDate), "Mia's phone", type)
        assertEquals("Saved on Mia's phone", words(ItemStatus.Saved("a.jpg", false)).text)
        assertEquals("Saved on Mia's phone as a (1).jpg", words(ItemStatus.Saved("a (1).jpg", true)).text)
        assertTrue(words(ItemStatus.Saved("a.jpg", false), noDate = 1).text.contains("without its file date"))
        assertEquals("Already on Mia's phone", words(ItemStatus.AlreadyOnPc("a.jpg")).text)
        assertTrue(words(ItemStatus.NotSent(StopReason.DiskFull(null)), Device.TV).text.contains("Files sent to it earlier"))
        assertEquals("Mia's phone is full.", words(ItemStatus.NotSent(StopReason.DiskFull(null))).text)
        assertTrue(words(ItemStatus.NotSent(StopReason.Closed)).text.contains("doesn't answer"))
        for (r in FailReason.values()) words(ItemStatus.Failed(r)).let { assertTrue("$r", it.failed && it.text.isNotEmpty()) }
    }
}
