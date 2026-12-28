package app.ferry

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import app.ferry.cast.CastPlan
import app.ferry.core.HostPort
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CastState
import app.ferry.media.CastFiles
import app.ferry.media.MediaPick
import app.ferry.probe.Probe
import app.ferry.service.CastService
import app.ferry.service.Notifications
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.CastSinkImpl

/**
 * Ph18: a phone cast through the debug loopback (the TV's receiver in this app, as `CastLoopbackTest`) started from
 * the test instead of the picker, for the service-side classes (`CastIdleTest`, `CastNotificationTest`) and
 * `ControllerTest`. Media: `push_cast_media` (CAST_60s.mp4, CAST_1..3.jpg).
 */
object CastHelpers {
    val loopback = HostPort("127.0.0.1", CastReceiverHost.PORT)
    val tv: CastState get() = CastSinkImpl.snapshot

    fun launchLoopback(idleMs: Long = 0, open: String? = null): ActivityScenario<MainActivity> {
        val i = Intent(Probe.context, MainActivity::class.java).putExtra(DeviceMode.EXTRA_CAST_RECEIVER, true)
        if (idleMs > 0) i.putExtra(MainActivity.EXTRA_CAST_IDLE_MS, idleMs)
        if (open != null) i.putExtra(MainActivity.EXTRA_OPEN, open)
        val sc = ActivityScenario.launch<MainActivity>(i)
        SendHelpers.waitUntil("cast receiver listening", 15_000) { CastReceiverHost.listening }
        return sc
    }

    /** MediaStore id of the pushed file [name] (polls up to 60 s, as `SendHelpers.findImage`). */
    fun pick(name: String, video: Boolean): MediaPick {
        val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val deadline = System.currentTimeMillis() + 60_000
        while (true) {
            Probe.context.contentResolver.query(base, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(name), null)
                ?.use { c -> if (c.moveToFirst()) return MediaPick(c.getLong(0), video) }
            check(System.currentTimeMillis() < deadline) { "$name never appeared in MediaStore" }
            Thread.sleep(500)
        }
    }

    /** Hands a cast of [names] to CastService from the visible activity (as Play on TV does) and waits until the TV shows it. */
    fun startCast(sc: ActivityScenario<MainActivity>, kind: String, names: List<String>, intervalMs: Long = 3_000) {
        val video = kind == CastRequest.VIDEO
        val files = CastFiles.build(Probe.context.contentResolver, names.map { pick(it, video) })
        check(files.size == names.size) { "cast files: ${files.map { it.name }}" }
        sc.onActivity {
            val id = AppGraph.casting.handOver(CastPlan(loopback, "Loopback TV", kind, files, intervalMs))
            CastService.start(it, id)
        }
        SendHelpers.waitUntil("TV shows the $kind cast", 15_000) { tv.kind == kind && tv.playing }
    }

    fun serviceRunning(): Boolean =
        SendHelpers.shell("dumpsys activity services app.ferry/.service.CastService").contains("ServiceRecord")

    /**
     * Waits until Android has let go of the service. At times it still lists it although Ferry has stopped it (cause
     * unknown, three classes in a row): then what Android says about it goes to the job log.
     */
    fun waitServiceGone(timeoutMs: Long) {
        try {
            SendHelpers.waitUntil("CastService gone", timeoutMs) { !serviceRunning() }
        } catch (e: AssertionError) {
            for (line in SendHelpers.shell("dumpsys activity services app.ferry").lines()) Probe.record("services", line)
            throw e
        }
    }

    /** Ferry's casting notification as posted (own notifications are readable from the app, API 23+), or null. */
    fun castNotification(): Notification? =
        (Probe.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).activeNotifications
            .firstOrNull { it.id == Notifications.ID_CAST }?.notification

    fun actionTitles(n: Notification?): List<String> = n?.actions?.map { it.title.toString() }.orEmpty()
}
