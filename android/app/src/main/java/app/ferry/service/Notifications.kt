package app.ferry.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.ferry.AppGraph
import app.ferry.FerryApp
import app.ferry.MainActivity
import app.ferry.R
import app.ferry.cast.CastPhase
import app.ferry.cast.CastSession
import app.ferry.cast.CastStateMapper
import app.ferry.core.model.ControlRequest
import app.ferry.core.download.DownloadStatus
import app.ferry.core.upload.EngineState
import app.ferry.core.device.DeviceKey
import app.ferry.share.ReceiveNotices
import app.ferry.ui.phone.ReceiveText
import app.ferry.core.upload.Phase
import app.ferry.core.upload.Summary
import app.ferry.ui.common.TransferMath
import app.ferry.ui.common.TransferWords

/**
 * Notifications of the transfer (design §3.4, plan §4.5) [A6]: the ongoing progress notification of the
 * foreground service (updated ≤ 1/s by the service) and the separate **Results** notification posted after the
 * service has stopped. Tapping either opens the Transfer screen. If notifications are not allowed, nothing breaks.
 */
object Notifications {
    const val ID_PROGRESS = 101
    const val ID_RESULTS = 102
    const val ID_CAST = 103
    /** Ph15: the waiting send (queued / checks stopped) and "<PC> is back — tap to send". */
    const val ID_QUEUED = 104
    const val ID_TAP_TO_SEND = 105
    /** 2.2 Ph29c (M201): the TV standby listener's foreground notification (minimum importance). */
    const val ID_STANDBY = 106

    /** 2.3 Ph47: "12 files from Mia's phone", one per sender (the tag). */
    const val ID_RECEIVED = 107

    /** 2.3 Ph47: the service's notification while another device sends to this phone ([n]) or loads from it (null). */
    fun sharing(ctx: Context, n: ReceiveNotices.Notice?): Notification = NotificationCompat.Builder(ctx, FerryApp.CH_TRANSFERS)
        .setSmallIcon(R.drawable.ic_stat_ferry)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setContentTitle(if (n == null) ctx.getString(R.string.share_serving) else ReceiveText.of(ctx.resources, n))
        .setContentIntent(openScreen(ctx, if (n == null) MainActivity.OPEN_FERRY else MainActivity.OPEN_RECEIVED, if (n == null) 14 else 15))
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .build()

    /** 2.3 (design 3.2): Ferry isn't on the screen and files have arrived. Only Show: nothing here opens or installs a file. */
    fun postReceived(ctx: Context, n: ReceiveNotices.Notice) {
        val show = openScreen(ctx, MainActivity.OPEN_RECEIVED, 15)
        val b = NotificationCompat.Builder(ctx, FerryApp.CH_RESULTS)
            .setSmallIcon(R.drawable.ic_stat_ferry)
            .setContentTitle(ReceiveText.of(ctx.resources, n))
            .setAutoCancel(true)
            .setContentIntent(show)
            .addAction(0, ctx.getString(R.string.received_show), show)
        try {
            NotificationManagerCompat.from(ctx).notify(n.from, ID_RECEIVED, b.build())
            AppGraph.event("notif", "name" to "received", "posted" to 1)
        } catch (e: SecurityException) { // not allowed: the bar says it when Ferry opens
            AppGraph.log("share", "notification not shown: $e")
        }
    }

    fun cancelReceived(ctx: Context) {
        try {
            val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
            for (s in nm.activeNotifications) if (s.id == ID_RECEIVED) nm.cancel(s.tag, s.id)
        } catch (e: RuntimeException) {
            AppGraph.log("share", "notification not taken away: $e")
        }
    }

    fun progress(ctx: Context, s: EngineState?, runId: Long = 0): Notification {
        val w = TransferWords(ctx.resources)
        val b = NotificationCompat.Builder(ctx, FerryApp.CH_TRANSFERS)
            .setSmallIcon(R.drawable.ic_stat_ferry)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openTransfer(ctx))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, ctx.getString(R.string.cancel), serviceAction(ctx, TransferService.ACTION_CANCEL, 1) { putExtra(TransferService.EXTRA_RUN, runId) })
            // L4, M25-C1: "Feedback" on the send notification → Transfer screen with the note dialog.
            .addAction(0, ctx.getString(R.string.wrong_menu), wrongFromSend(ctx))
        if (s == null) {
            b.setContentTitle(ctx.getString(R.string.preparing)).setProgress(0, 0, true)
        } else {
            b.setContentTitle(w.notificationTitle(s))
            w.detail(s).takeIf { it.isNotEmpty() }?.let { b.setContentText(it) }
            when (s.phase) {
                Phase.Sending -> b.setProgress(1000, (TransferMath.fraction(s) * 1000).toInt(), false)
                Phase.Idle, Phase.Checking -> b.setProgress(0, 0, true)
                else -> {}
            }
        }
        return b.build()
    }

    /** "18 saved · 2 already on PC" (+ "2 failed. Tap to retry" with a Retry action) [A22]. */
    fun postResults(ctx: Context, s: Summary, pcName: String, deviceType: String = app.ferry.core.device.Device.PC, runId: Long = 0) {
        val w = TransferWords(ctx.resources)
        val extras = w.summaryExtras(s, pcName, deviceType)
        val b = NotificationCompat.Builder(ctx, FerryApp.CH_RESULTS)
            .setSmallIcon(R.drawable.ic_stat_ferry)
            .setContentTitle(w.summary(s, pcName, deviceType))
            .setAutoCancel(true)
            .setContentIntent(openTransfer(ctx))
        if (extras.isNotEmpty()) {
            b.setContentText(extras.last()).setStyle(NotificationCompat.BigTextStyle().bigText(extras.joinToString("\n")))
        }
        if (TransferMath.retryable(s) > 0) {
            // Retry opens Ferry, which retries from the visible screen, or says that the list is gone when the
            // process was closed in the meantime (the queue is in memory [H16]; audit O5): never a silent no-op.
            b.addAction(0, ctx.getString(R.string.retry), retryFromApp(ctx, runId))
        }
        try {
            NotificationManagerCompat.from(ctx).notify(ID_RESULTS, b.build())
            app.ferry.AppGraph.event("notif", "name" to "results", "posted" to 1)
        } catch (e: SecurityException) { // notifications not allowed: the summary is on the Transfer screen
            AppGraph.log("transfer", "results notification not shown: $e")
        }
    }

    /**
     * Ph15 (M5, D2): quiet "Waiting for <PC> — checks about every 15 minutes" with Cancel; after the checks stopped
     * (day 3) "Waiting for <PC> — open Ferry to check again". A tap opens Ferry (which re-arms the checks).
     */
    fun postQueued(ctx: Context, pcName: String?, queue: String, stopped: Boolean = false) {
        val pc = pcName ?: ctx.getString(R.string.your_pc)
        val b = NotificationCompat.Builder(ctx, FerryApp.CH_TRANSFERS)
            .setSmallIcon(R.drawable.ic_stat_ferry)
            .setSilent(true)
            .setContentTitle(ctx.getString(if (stopped) R.string.queued_stopped else R.string.queued_title, pc))
            .setContentIntent(openTransfer(ctx))
            .addAction(0, ctx.getString(R.string.cancel), serviceAction(ctx, TransferService.ACTION_CANCEL_QUEUE, 10) { putExtra(TransferService.EXTRA_QUEUES, arrayOf(queue)) })
        try {
            NotificationManagerCompat.from(ctx).notify(ID_QUEUED, b.build())
            AppGraph.event("notif", "name" to if (stopped) "queued_stopped" else "queued", "posted" to 1)
        } catch (e: SecurityException) { // the Home banner says the same
            AppGraph.log("queue", "queued notification not shown: $e")
        }
    }

    /** H71, M25-C7: the PC is back but Ferry may not start sending from the background. */
    fun postTapToSend(ctx: Context, pcName: String?, queues: List<String>? = null) {
        val pc = pcName ?: ctx.getString(R.string.your_pc)
        val b = NotificationCompat.Builder(ctx, FerryApp.CH_RESULTS)
            .setSmallIcon(R.drawable.ic_stat_ferry)
            .setContentTitle(ctx.getString(R.string.tap_to_send, pc))
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, 11, tapToSendIntent(ctx, queues), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        try {
            NotificationManagerCompat.from(ctx).notify(ID_TAP_TO_SEND, b.build())
            AppGraph.event("notif", "name" to "tap_to_send", "posted" to 1)
        } catch (e: SecurityException) {
            AppGraph.log("queue", "tap-to-send notification not shown: $e")
        }
    }

    /** The tap-to-send notification's intent; `WaitForPcNoExemptB` starts exactly this one [PS2]. */
    fun tapToSendIntent(ctx: Context, queues: List<String>? = null): Intent = Intent(ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_TRANSFER)
        .putExtra(MainActivity.EXTRA_RESUME, true)
        .apply { queues?.let { putExtra(TransferService.EXTRA_QUEUES, it.toTypedArray()) } }

    fun cancelQueued(ctx: Context) {
        try {
            NotificationManagerCompat.from(ctx).cancel(ID_QUEUED)
            NotificationManagerCompat.from(ctx).cancel(ID_TAP_TO_SEND)
        } catch (e: SecurityException) {
        }
    }

    fun cancelResults(ctx: Context) {
        try {
            NotificationManagerCompat.from(ctx).cancel(ID_RESULTS)
        } catch (e: SecurityException) {
        }
    }

    fun notifyProgress(ctx: Context, n: Notification) {
        try {
            NotificationManagerCompat.from(ctx).notify(ID_PROGRESS, n)
        } catch (e: SecurityException) {
        }
    }

    /**
     * The same ongoing notification while only outbox downloads run (Ph7): "Downloading report.pdf" + "45 % · 2 more
     * waiting", or "Waiting for <PC>…" ([waitingFor] = the device whose file it is); Cancel stops all downloads; a tap opens From PC.
     */
    fun downloadProgress(ctx: Context, st: Map<Int, DownloadStatus>, waitingFor: DeviceKey?): Notification {
        val b = NotificationCompat.Builder(ctx, FerryApp.CH_TRANSFERS)
            .setSmallIcon(R.drawable.ic_stat_ferry)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openScreen(ctx, MainActivity.OPEN_FROM_PC, 3))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, ctx.getString(R.string.cancel), serviceAction(ctx, TransferService.ACTION_CANCEL_DOWNLOADS, 4))
        val running = st.entries.firstOrNull { it.value is DownloadStatus.Running }
        val queued = st.values.count { it is DownloadStatus.Queued }
        if (waitingFor != null) {
            b.setContentTitle(ctx.getString(R.string.waiting_for_pc, waitingFor.name.ifBlank { ctx.getString(R.string.your_pc) })).setProgress(0, 0, true)
        } else if (running != null) {
            val r = running.value as DownloadStatus.Running
            val name = AppGraph.downloads.file(running.key)?.name ?: ""
            val pct = if (r.total > 0) (r.got * 100 / r.total).toInt() else 0
            b.setContentTitle(ctx.getString(R.string.notif_downloading, name))
                .setContentText(ctx.getString(R.string.notif_download_detail, pct, queued))
                .setProgress(100, pct, false)
        } else {
            b.setContentTitle(ctx.getString(R.string.notif_downloading, "")).setProgress(0, 0, true)
        }
        return b.build()
    }

    /**
     * The casting notification (design §6, M17, M25-C1, CP115): "Playing on <TV>", the item and Paused / its position;
     * `MediaStyle` without a media session, public on the lock screen. Video: ⏯, −10 s, +10 s, ⏭, ■ (compact ⏯ ⏭ ■);
     * slideshow: ⏮, ⏯, ⏭, ■ (B180). A tap opens the controller [A24, PS17].
     */
    fun cast(ctx: Context, s: CastSession?): Notification {
        val b = NotificationCompat.Builder(ctx, FerryApp.CH_CASTING)
            .setSmallIcon(R.drawable.ic_stat_cast) // a TV, not the upload arrow (Ph10)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setContentIntent(openScreen(ctx, MainActivity.OPEN_REMOTE, 5))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val tv = s?.tvName ?: ctx.getString(R.string.your_tv)
        val style = androidx.media.app.NotificationCompat.MediaStyle()
        if (s == null || s.phase != CastPhase.Playing) {
            b.setContentTitle(ctx.getString(R.string.cast_starting, tv))
            b.addAction(R.drawable.ic_stop, ctx.getString(R.string.remote_stop), castAction(ctx, ControlRequest.STOP, 8))
            style.setShowActionsInCompactView(0)
        } else {
            b.setContentTitle(ctx.getString(R.string.cast_playing_on, tv))
            val st = s.tvState
            if (st != null && st.title != null) {
                val parts = listOfNotNull(st.title, CastStateMapper.progress(st).takeIf { it.isNotEmpty() },
                    if (!st.playing) ctx.getString(R.string.cast_paused) else null)
                b.setContentText(parts.joinToString(" · "))
            }
            val playing = st?.playing != false
            val toggle = NotificationCompat.Action(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow,
                ctx.getString(if (playing) R.string.remote_pause else R.string.remote_play), castAction(ctx, ControlRequest.TOGGLE, 6),
            )
            val next = NotificationCompat.Action(R.drawable.ic_skip_next, ctx.getString(R.string.remote_next), castAction(ctx, ControlRequest.NEXT, 7))
            val stop = NotificationCompat.Action(R.drawable.ic_stop, ctx.getString(R.string.remote_stop), castAction(ctx, ControlRequest.STOP, 8))
            if (s.kind == app.ferry.core.model.CastRequest.VIDEO) {
                b.addAction(toggle)
                b.addAction(R.drawable.ic_replay_10, ctx.getString(R.string.notif_back10), castAction(ctx, ControlRequest.SEEK, 12, -10_000))
                b.addAction(R.drawable.ic_forward_10, ctx.getString(R.string.notif_fwd10), castAction(ctx, ControlRequest.SEEK, 13, 10_000))
                b.addAction(next)
                b.addAction(stop)
                style.setShowActionsInCompactView(0, 3, 4)
            } else {
                b.addAction(R.drawable.ic_skip_previous, ctx.getString(R.string.remote_prev), castAction(ctx, ControlRequest.PREV, 14))
                b.addAction(toggle)
                b.addAction(next)
                b.addAction(stop)
                style.setShowActionsInCompactView(1, 2, 3)
            }
        }
        b.setStyle(style)
        return b.build()
    }

    fun notifyCast(ctx: Context, n: Notification) {
        try {
            NotificationManagerCompat.from(ctx).notify(ID_CAST, n)
        } catch (e: SecurityException) {
        }
    }

    /** The casting notification's actions → CastService (getForegroundService on 26+, getService on 25). */
    private fun castAction(ctx: Context, action: String, code: Int, deltaMs: Long = 0L): PendingIntent {
        val i = Intent(ctx, CastService::class.java).setAction(
            if (action == ControlRequest.STOP) CastService.ACTION_STOP else CastService.ACTION_CONTROL,
        ).putExtra(CastService.EXTRA_ACTION, action).putExtra(CastService.EXTRA_DELTA_MS, deltaMs)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(ctx, code, i, flags)
        else PendingIntent.getService(ctx, code, i, flags)
    }

    private fun openTransfer(ctx: Context): PendingIntent = openScreen(ctx, MainActivity.OPEN_TRANSFER, 0)

    /** The Results notification's Retry: the Transfer screen with `retry = true` (handled in `MainActivity.openFrom`). */
    internal fun retryIntent(ctx: Context, runId: Long = 0): Intent = Intent(ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_TRANSFER)
        .putExtra(MainActivity.EXTRA_RETRY, true)
        .putExtra(TransferService.EXTRA_RUN, runId)

    /** The send notification's "Feedback" (L4): Ferry's Transfer screen opens with the dialog. */
    internal fun wrongIntent(ctx: Context): Intent = Intent(ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_TRANSFER)
        .putExtra(MainActivity.EXTRA_WRONG, true)

    private fun wrongFromSend(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 9, wrongIntent(ctx), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun retryFromApp(ctx: Context, runId: Long): PendingIntent = PendingIntent.getActivity(
        ctx, 4, retryIntent(ctx, runId), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openScreen(ctx: Context, open: String, code: Int): PendingIntent = PendingIntent.getActivity(
        ctx, code,
        Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, open)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Notification actions start the service directly [A6]: getForegroundService on 26+, getService on 25. */
    private fun serviceAction(ctx: Context, action: String, code: Int, extras: Intent.() -> Unit = {}): PendingIntent {
        val i = Intent(ctx, TransferService::class.java).setAction(action).apply(extras)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(ctx, code, i, flags)
        else PendingIntent.getService(ctx, code, i, flags)
    }
}
