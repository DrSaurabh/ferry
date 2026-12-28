package app.ferry

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiSelector
import app.ferry.core.model.ReceivedItem
import app.ferry.core.HostPort
import app.ferry.core.reader.DocRef
import app.ferry.player.ResumeRule
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.send.PreviewProbe
import app.ferry.ui.reader.PdfPageRenderer
import app.ferry.ui.reader.phone.PhoneReaderProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Code audit CO304, CO305, CO315 on the phone: a PDF with one damaged page, and a video in Received that goes on where it stopped. */
@RunWith(AndroidJUnit4::class)
class DamagedPagePhoneTest {
    private val ctx get() = Probe.context
    private val made = mutableListOf<File>()
    private val idleBefore = Configurator.getInstance().waitForIdleTimeout

    private fun file(name: String, b: ByteArray) = File(ctx.cacheDir, name).apply { writeBytes(b); made += this }

    @After fun tidy() {
        made.forEach { it.delete() }
        Configurator.getInstance().waitForIdleTimeout = idleBefore
    }

    @Test fun oneDamagedPageStopsOnlyItself() {
        PdfPageRenderer(file("damaged.pdf", DamagedPdf.bytes())).use { r ->
            assertEquals(3, r.pageCount)
            assertTrue(r.pageSize(0).first > 0)
            repeat(2) {
                try {
                    r.pageSize(1)
                    fail("the page isn't there")
                } catch (e: Exception) {
                    Probe.record("damaged_page", "$e")
                }
            }
            assertTrue("the page after it", r.pageSize(2).first > 0)
            assertTrue("and the one before it", r.pageSize(0).first > 0)
        }
    }

    @Test fun theOthersCanBeRead() {
        AppGraph.docs.clear()
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val f = file("damaged.pdf", DamagedPdf.bytes())
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { it.nav!!.push(Screen.Reader(DocRef(f.name, f.length(), f.lastModified(), uri = Uri.fromFile(f).toString()))) }
            fun page(n: Int) = SendHelpers.waitUntil("page ${n + 1}", 20_000) { PhoneReaderProbe.ready && PhoneReaderProbe.pdf?.page == n }
            page(0)
            val p = PhoneReaderProbe.pdf!!
            sc.onActivity { p.turn(1) }
            SendHelpers.waitUntil("page 2 says that it can't be shown", 20_000) { PhoneReaderProbe.message == R.string.reader_page_broken && p.page == 1 }
            SendHelpers.settle()
            Shots.take("reader-damaged-page")
            val next = ctx.getString(R.string.reader_next)
            SendHelpers.tapUntil(next, By.text(next), UiSelector().text(next)) { p.page == 2 }
            page(2)
            sc.onActivity { p.goTo(1, "test") }
            SendHelpers.waitUntil("again", 20_000) { PhoneReaderProbe.message == R.string.reader_page_broken }
            val prev = ctx.getString(R.string.reader_prev)
            SendHelpers.tapUntil(prev, By.text(prev), UiSelector().text(prev)) { p.page == 0 }
            page(0)
        }
    }

    /** CO305 (A2, "User" line): the film the PC sent goes on where he stopped; one that can't be played says so. */
    @Test fun aReceivedVideoGoesOn() {
        Configurator.getInstance().waitForIdleTimeout = 500
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val pcF = HostPort.parse(Probe.arg("pcF", "10.0.2.2:18771"))!!
        val b = Probe.http.newCall(okhttp3.Request.Builder().url("http://$pcF/api/v1/fs/file?root=T&p=Photos&p=Films&p=Film%20one.mp4").build()).execute().use {
            assertEquals(200, it.code)
            it.body!!.bytes()
        }
        val stamp = System.currentTimeMillis()
        val film = file("film-$stamp.mp4", b)
        val broken = file("broken-$stamp.mp4", ByteArray(5_000) { (it * 7).toByte() })
        fun item(f: File, at: Long) = ReceivedItem(f.name, f.length(), "Home PC", "Movies/Ferry", Uri.fromFile(f).toString(), at)
        val one = item(film, stamp)
        AppGraph.received.add(one)
        AppGraph.received.add(item(broken, stamp + 1))
        AppGraph.resume.save(ResumeRule.key(one.name, one.size, one.atMs), 60_000, 120_000)
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, Tab.Pc)
            sc.onActivity { it.nav!!.push(Screen.Received) }
            SendHelpers.tapUntil(one.name, By.text(one.name), UiSelector().text(one.name)) { PreviewProbe.open }
            SendHelpers.waitUntil("continued", 30_000) { PreviewProbe.continuedMs == 60_000L }
            SendHelpers.device.pressBack()
            SendHelpers.waitUntil("closed", 10_000) { !PreviewProbe.open }
            SendHelpers.tapUntil(broken.name, By.text(broken.name), UiSelector().text(broken.name)) { PreviewProbe.open }
            SendHelpers.waitText(ctx.getString(R.string.preview_cant_show), 20_000)
            SendHelpers.waitUntil("no player behind the words", 5_000) { SendHelpers.clearNodeCache(); !SendHelpers.device.hasObject(By.res(ctx.packageName, "exo_play_pause")) }
            Shots.take("preview-cant-show")
        }
    }
}
