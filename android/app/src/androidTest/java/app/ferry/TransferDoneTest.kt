package app.ferry

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.upload.Phase
import app.ferry.media.MediaPick
import app.ferry.media.SendCoordinator
import app.ferry.media.SendRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.service.Notifications
import app.ferry.ui.common.TransferWords
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.TransferProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phone suite, Ph14 (U3, P11, L4/M25-C1): two picked photos go to PC-A; the send notification carries Cancel and
 * "Feedback"; the finished Transfer screen's title is "Done — N sent to <PC>" (+ "· M already on the PC"),
 * the Results notification says the same, rows show thumbnails; the notification's "Feedback" opens the
 * note dialog and logs `wrong screen=send_notification`; **Done** goes Home. Checks on app state (B57).
 */
@RunWith(AndroidJUnit4::class)
class TransferDoneTest {
    private val ctx get() = Probe.context

    @Test
    fun doneTitleButtonAndNotification() {
        LaunchHelpers.cleanPrefs(welcomeDone = true) // manual = PC-A
        val picks = listOf("PICK_A3.jpg", "PICK_B2.jpg").map { MediaPick(SendHelpers.findImage(it).id, false) }
        LaunchHelpers.launch(open = MainActivity.OPEN_TRANSFER).use { sc ->
            SendHelpers.waitConnected()
            PhoneNav.waitScreen(sc, Screen.Transfer)
            val runs = SendHelpers.finishedRuns()
            TransferProbe.thumbsShown = 0
            val p = runBlocking { SendCoordinator.prepare(ctx, SendRequest.Picks(picks)) }
            assertTrue("batch header on every item", p.items.all { it.meta?.batch?.endsWith(";2") == true })
            SendCoordinator.start(ctx, p)

            // The send notification's actions (L4, M25-C1): Cancel + Feedback.
            val n = Notifications.progress(ctx, AppGraph.transfers.state.value)
            val actions = (0 until NotificationCompat.getActionCount(n)).map { NotificationCompat.getAction(n, it)!!.title.toString() }
            Probe.record("send_notification_actions", actions)
            assertEquals(listOf(ctx.getString(R.string.cancel), ctx.getString(R.string.wrong_menu)), actions)

            SendHelpers.waitTransfer("finished") { SendHelpers.finishedRuns() > runs && it?.phase == Phase.Finished }
            val s = AppGraph.transfers.state.value!!
            val words = TransferWords(ctx.resources)
            val title = words.summary(s.summary!!, words.pcName(s))
            Probe.record("done_title", title)
            assertTrue(title, title.startsWith("Done — ${s.summary!!.saved} sent to "))
            if (s.summary!!.alreadyOnPc > 0) assertTrue(title, title.endsWith("· ${s.summary!!.alreadyOnPc} already on the PC"))
            SendHelpers.waitText(title)
            SendHelpers.waitUntil("row thumbnails shown (P11)", 15_000) { TransferProbe.thumbsShown >= 2 }
            SendHelpers.settle()
            Shots.take("transfer-done")

            // U3: the Results notification says the same.
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            SendHelpers.waitUntil("Results notification = screen title", 15_000) {
                nm.activeNotifications.any {
                    it.id == Notifications.ID_RESULTS && it.notification.extras.getCharSequence(NotificationCompat.EXTRA_TITLE)?.toString() == title
                }
            }

            // L4: the send notification's "Feedback" → note dialog → marker.
            ctx.startActivity(Notifications.wrongIntent(ctx))
            SendHelpers.waitText(ctx.getString(R.string.wrong_text)) // RF1: the title is now the same word as the button
            SendHelpers.settle()
            Shots.take("transfer-wrong-from-notification")
            SendHelpers.tap(ctx.getString(R.string.wrong_skip))
            SendHelpers.waitUntil("wrong marker from the send notification", 10_000) { SendHelpers.logged(" wrong screen=send_notification") }

            // U3: Done → Home.
            SendHelpers.tap(ctx.getString(R.string.done))
            PhoneNav.waitScreen(sc, PhoneNav.sendRoot, "Done → the Send tab (Ph23)")
            SendHelpers.waitUntil("back result=done", 5_000) { SendHelpers.logged("back screen=transfer result=done") }
        }
    }
}
