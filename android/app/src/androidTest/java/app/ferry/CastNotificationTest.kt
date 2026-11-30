package app.ferry

import android.app.Notification
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.cast.CastPhase
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CastState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.tv.CastSinkImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph18 (R9, M15 "notification actions only", M25-C1, CP115): while a phone cast video plays, the casting notification
 * is a `MediaStyle` notification (no session), public, with 5 actions ⏯, −10 s, +10 s, ⏭, ■; ⏯ and +10 s reach the
 * loopback TV; ■ stops the TV and the notification goes away. The actions' PendingIntents are sent from the test (the
 * shade's layout is the system's); a screenshot of the shade is kept for review.
 */
@RunWith(AndroidJUnit4::class)
class CastNotificationTest {
    private val ctx get() = Probe.context
    private val tv get() = CastHelpers.tv
    private val phone get() = AppGraph.casting.session.value

    private fun waitActions(what: String, cond: (List<String>) -> Boolean): Notification {
        var n: Notification? = null
        SendHelpers.waitUntil(what, 15_000) {
            n = CastHelpers.castNotification()
            cond(CastHelpers.actionTitles(n))
        }
        return n!!
    }

    @Test
    fun fiveActionsWhileAVideoPlays() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        CastHelpers.launchLoopback().use { sc ->
            CastHelpers.startCast(sc, CastRequest.VIDEO, listOf("CAST_60s.mp4"))
            SendHelpers.waitUntil("phone session playing", 15_000) { phone?.phase == CastPhase.Playing && phone?.tvState?.playing == true }
            val pause = ctx.getString(R.string.remote_pause)
            val play = ctx.getString(R.string.remote_play)
            val rest = listOf(ctx.getString(R.string.notif_back10), ctx.getString(R.string.notif_fwd10), ctx.getString(R.string.remote_next), ctx.getString(R.string.remote_stop))
            var n = waitActions("5 actions with Pause") { it == listOf(pause) + rest }
            Probe.record("cast_notification_actions", CastHelpers.actionTitles(n))
            assertEquals("MediaStyle", "android.app.Notification\$MediaStyle", n.extras.getString(Notification.EXTRA_TEMPLATE))
            assertEquals("public on the lock screen", Notification.VISIBILITY_PUBLIC, n.visibility)
            SendHelpers.device.openNotification()
            SendHelpers.waitText(ctx.getString(R.string.cast_playing_on).substringBefore("%"), 10_000)
            SendHelpers.settle()
            Shots.take("cast-notification-media")
            SendHelpers.device.pressBack()

            // ⏯ pauses the TV; the notification then offers Play.
            n.actions[0].actionIntent.send()
            SendHelpers.waitUntil("paused on the TV", 5_000) { !tv.playing }
            val pausedAt = tv.positionMs
            n = waitActions("Play after the pause") { it.firstOrNull() == play }
            // +10 s
            n.actions[2].actionIntent.send()
            SendHelpers.waitUntil("+10 s on the TV", 5_000) { tv.positionMs >= pausedAt + 9_000 }
            // ⏯ plays again
            n.actions[0].actionIntent.send()
            SendHelpers.waitUntil("playing again", 5_000) { tv.playing }
            // ■ stops the TV, the session and the notification.
            n = waitActions("Pause again") { it.firstOrNull() == pause }
            n.actions[4].actionIntent.send()
            SendHelpers.waitUntil("TV idle after Stop", 10_000) { CastSinkImpl.show.value == null && tv.kind == CastState.IDLE }
            SendHelpers.waitUntil("phone session ended", 10_000) { phone?.phase == CastPhase.Ended }
            SendHelpers.waitUntil("notification gone", 10_000) { CastHelpers.castNotification() == null }
            SendHelpers.waitUntil("CastService gone", 15_000) { !CastHelpers.serviceRunning() }
            assertTrue(SendHelpers.logged("svc.stop name=cast reason=stopped"))
            assertTrue("notification taps logged", SendHelpers.logged("notif name=cast tapped=1 action=toggle"))
            Probe.record("cast_received", CastSinkImpl.received.toList())
        }
    }
}
