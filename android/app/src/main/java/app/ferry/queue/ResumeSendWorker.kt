package app.ferry.queue

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.ferry.AppGraph
import app.ferry.net.ConnectionState
import app.ferry.service.Notifications
import app.ferry.service.TransferService
import app.ferry.ui.common.Battery

/**
 * One check of a waiting send (design §5.4, M5, H71, M25-C7/C12): queue? → Wi-Fi? → PC (remembered address, then
 * one discovery: `ConnectionManager.relocate`) → start `TransferService` with the saved queue (battery exemption),
 * else the "<PC> is back — tap to send" notification. Every run logs `work.run found= ms=`.
 */
class ResumeSendWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val t0 = System.currentTimeMillis()
        val g = AppGraph
        if (g.transfers.busy) {
            g.event("work.run", "found" to "busy", "ms" to 0)
            return Result.success()
        }
        val q = g.sendQueue.read()
        var action = ResumeDecision.beforeLocate(q, t0, g.prefs.waitingSince, wifi = true)
        var found = "no"
        var pcName = q?.pc?.name
        if (action == null) {
            val api = g.connection.relocate(quiet = true)
            (g.connection.state.value as? ConnectionState.Connected)?.name?.let { pcName = it } // the name it has now
            val noWifi = g.connection.state.value == ConnectionState.NoWifi
            if (api != null) found = "yes" else if (noWifi) found = "no_wifi"
            action = if (noWifi) ResumeAction.Skip("no_wifi") else ResumeDecision.afterLocate(api != null, Battery.isIgnoringOptimizations(ctx))
        } else if (action is ResumeAction.StopChecks) {
            found = action.why
        }
        g.event("work.run", "found" to found, "ms" to (System.currentTimeMillis() - t0))
        when (action) {
            is ResumeAction.Skip -> g.log("queue", "check: ${action.why}")
            is ResumeAction.StopChecks -> stopChecks(ctx, action.why, pcName)
            ResumeAction.StartService -> {
                val i = Intent(ctx, TransferService::class.java).setAction(TransferService.ACTION_RESUME)
                    .putExtra(TransferService.EXTRA_SRC, "worker")
                try {
                    ContextCompat.startForegroundService(ctx, i)
                } catch (e: IllegalStateException) { // incl. ForegroundServiceStartNotAllowedException (31+), C7
                    g.log("queue", "service start refused: $e")
                    Notifications.postTapToSend(ctx, pcName)
                }
            }
            ResumeAction.PostTapToSend -> Notifications.postTapToSend(ctx, pcName)
        }
        return Result.success()
    }

    private fun stopChecks(ctx: Context, why: String, pc: String?) {
        ResumeScheduler.cancel(ctx)
        if (why == "three_days") { // C12, D2: the queue stays; opening Ferry re-arms the checks
            AppGraph.prefs.checksStopped = true
            Notifications.postQueued(ctx, pc, stopped = true)
        }
        AppGraph.log("queue", "checks stopped: $why")
    }
}
