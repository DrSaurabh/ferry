package app.ferry.queue

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.ferry.AppGraph
import app.ferry.service.Notifications
import app.ferry.service.TransferService
import app.ferry.ui.common.Battery

/**
 * One check of the waiting sends (design §5.4, M5, H71, M25-C7/C12): line empty? → for each queue: files? three days? → **its own
 * PC** there (2.3, rule 0: `AppGraph.lookFor`, never the chosen one)? → start `TransferService` with the queues whose PC was
 * found (battery exemption), else the "<PC> is back — tap to send" notification. Every look logs `work.run found= ms=`.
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
        val there = mutableListOf<Pair<String, String>>() // file key, the PC's name now
        var goOn = false
        val queues = g.sendQueues.read()
        if (queues.isEmpty()) g.event("work.run", "found" to "no_queue", "ms" to 0)
        for ((key, q) in queues) {
            if (g.sendQueues.waits.stopped(key)) continue
            val t = System.currentTimeMillis()
            var action = ResumeDecision.beforeLocate(q, t0, g.sendQueues.waits.since(key), wifi = true)
            var found = "no"
            var pcName = q.pc.name.ifBlank { null }
            if (action == null) {
                val look = g.lookFor(q)
                pcName = look.name
                if (look.found) found = "yes" else if (look.noWifi) found = "no_wifi"
                action = if (look.noWifi) ResumeAction.Skip("no_wifi") else ResumeDecision.afterLocate(look.found, Battery.isIgnoringOptimizations(ctx))
            } else if (action is ResumeAction.StopChecks) {
                found = action.why
            }
            g.event("work.run", "found" to found, "ms" to (System.currentTimeMillis() - t))
            when (action) {
                is ResumeAction.Skip -> g.log("queue", "check: ${action.why}")
                is ResumeAction.StopChecks -> stopChecks(ctx, key, action.why, pcName)
                ResumeAction.StartService, ResumeAction.PostTapToSend -> there += key to pcName.orEmpty()
            }
            goOn = goOn || action !is ResumeAction.StopChecks
        }
        if (!goOn) ResumeScheduler.cancel(ctx)
        if (there.isEmpty()) return Result.success()
        val keys = there.map { it.first }
        if (Battery.isIgnoringOptimizations(ctx)) {
            val i = Intent(ctx, TransferService::class.java).setAction(TransferService.ACTION_RESUME)
                .putExtra(TransferService.EXTRA_SRC, "worker").putExtra(TransferService.EXTRA_QUEUES, keys.toTypedArray())
            try {
                ContextCompat.startForegroundService(ctx, i)
                return Result.success()
            } catch (e: IllegalStateException) { // incl. ForegroundServiceStartNotAllowedException (31+), C7
                g.log("queue", "service start refused: $e")
            }
        }
        Notifications.postTapToSend(ctx, there.first().second, keys)
        return Result.success()
    }

    /** Of this queue only; the periodic work itself goes on while another one is checked. */
    private fun stopChecks(ctx: Context, key: String, why: String, pc: String?) {
        if (why == "three_days") { // C12, D2: the queue stays; opening Ferry re-arms the checks
            AppGraph.sendQueues.waits.stop(key)
            Notifications.postQueued(ctx, pc, key, stopped = true)
        }
        AppGraph.log("queue", "checks stopped: $why")
    }
}
