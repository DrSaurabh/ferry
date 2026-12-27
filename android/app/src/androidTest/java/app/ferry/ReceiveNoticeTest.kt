package app.ferry

import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.media.DownloadSinks.Place
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.service.Notifications
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.send.PreviewProbe
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import kotlin.random.Random

/**
 * 2.3 Ph47 (design §3.2 Notice; rule 0, clause 9): the bar, the notification and the list Received. The first test's files come
 * from the host's real PC client (suite step `peer_send 3`). An arrived APK or program has nothing that opens or installs it.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ReceiveNoticeTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device
    private val stamp = "rn" + System.currentTimeMillis() % 10_000_000
    private val show get() = ctx.getString(R.string.received_show)

    /** Also the host's three files: in a second attempt on the same emulator they would come as "from-pc-01 (1).bin". */
    @After fun tidy() {
        ShareClient.waitOff()
        Place.values().forEach { p -> PublicFolders.list(p).filter { it.name.contains(stamp) || it.name.startsWith("from-pc-") }.forEach { it.delete() } }
    }

    private fun noOpenButton() {
        for (t in listOf(R.string.open, R.string.install)) assertFalse(ctx.getString(t), SendHelpers.hasFresh(By.text(ctx.getString(t))))
    }

    @Test fun a_threeFilesFromAPc() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        ShareClient.launch().use { sc ->
            SendHelpers.waitText("3 files from CI host", 240_000)
            SendHelpers.settle()
            Shots.take("receive-bar")
            SendHelpers.tapUntil("Show", By.text(show), UiSelector().text(show)) { PhoneNav.screen(sc) == Screen.Received }
            SendHelpers.waitText("from-pc-01.bin")
            SendHelpers.waitUntil("the line is gone", 5_000) { AppGraph.share.notices.value.isEmpty() }
            SendHelpers.settle()
            Shots.take("received-list")
            val rows = AppGraph.received.items.value.take(3)
            assertEquals(setOf("from-pc-01.bin", "from-pc-02.bin", "from-pc-03.bin"), rows.map { it.name }.toSet())
            assertEquals(setOf("CI host"), rows.map { it.from }.toSet())
            assertEquals(setOf("Download/Ferry"), rows.map { it.place }.toSet())
            assertTrue(rows.all { it.uri.startsWith("content://") })
            noOpenButton()
            d.pressBack()
            PhoneNav.waitSend(sc, "Back closes the list")
        }
    }

    @Test fun b_anApkAndAProgramAreOnlyFiles() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val files = mapOf("$stamp Ferry.apk" to Random(1).nextBytes(40_000), "$stamp Setup.exe" to Random(2).nextBytes(50_000),
            "$stamp photo.jpg" to ServerSafetyHelpers.jpeg)
        ShareClient.launch().use { sc ->
            files.entries.forEachIndexed { i, (n, b) -> ShareClient.send(n, b, "dddd;${i + 1};3").let { assertEquals("$it", 200, it.code) } }
            SendHelpers.waitText("3 files from Mia's phone")
            noOpenButton()
            SendHelpers.tapUntil("Show", By.text(show), UiSelector().text(show)) { PhoneNav.screen(sc) == Screen.Received }
            SendHelpers.waitText("$stamp Setup.exe")
            SendHelpers.settle()
            Shots.take("received-files")
            noOpenButton()
            for (n in listOf("$stamp Ferry.apk", "$stamp Setup.exe")) {
                SendHelpers.tap(n)
                SendHelpers.settle()
                assertEquals("a tap on $n does nothing", Screen.Received, PhoneNav.screen(sc))
                assertFalse(PreviewProbe.open)
                assertEquals("no installer, no other app", "app.ferry", d.currentPackageName)
            }
            SendHelpers.tapUntil("the photo", By.text("$stamp photo.jpg"), UiSelector().text("$stamp photo.jpg")) { PreviewProbe.open }
            SendHelpers.settle()
            Shots.take("received-photo")
            d.pressBack()
            SendHelpers.waitUntil("the photo is closed", 10_000) { !PreviewProbe.open }
            assertEquals(Screen.Received, PhoneNav.screen(sc))
        }
        for ((n, b) in files) assertArrayEquals(n, b, PublicFolders.list(if (n.endsWith("jpg")) Place.Pictures else Place.Downloads).single { it.name == n }.bytes())
    }

    /** Ferry has just left the screen; the notification says it, with Show and nothing else. */
    @Test fun c_aNotificationWhenFerryIsAway() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        ShareClient.launch().use { sc ->
            d.pressHome()
            SendHelpers.waitUntil("Ferry has left the screen", 10_000) { !AppGraph.share.rule.inFront }
            assertEquals(200, ShareClient.send("$stamp away.apk", Random(3).nextBytes(10_000), "eeee;1;1").code)
            fun posted(): Notification? = ctx.getSystemService(NotificationManager::class.java).activeNotifications
                .firstOrNull { it.id == Notifications.ID_RECEIVED }?.notification
            SendHelpers.waitUntil("the notification", 15_000) { posted() != null }
            val n = posted()!!
            assertEquals("1 file from Mia's phone", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals("only Show", listOf(show), n.actions.map { it.title.toString() })
            Probe.record("received_open", SendHelpers.shell("am start -n app.ferry/.MainActivity --es ${MainActivity.EXTRA_OPEN} ${MainActivity.OPEN_RECEIVED}").trim())
            PhoneNav.waitScreen(sc, Screen.Received, "what a tap on it opens")
            SendHelpers.waitText("$stamp away.apk")
            SendHelpers.waitUntil("the notification is gone", 5_000) { posted() == null }
        }
    }
}
