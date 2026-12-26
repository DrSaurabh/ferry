package app.ferry.queue

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import app.ferry.AppGraph
import java.util.concurrent.TimeUnit

/**
 * The one periodic check of a waiting send (M5, CP105/CP106): unique work [WORK], every 15 min, on unmetered
 * networks with the battery not low. Enqueued at the hand-over, cancelled when the queue ends [PO2], stopped after
 * 3 days (C12) and re-armed when Ferry is opened. 2.3: one check for all queues, three days for each. The TV never enqueues it.
 */
object ResumeScheduler {
    const val WORK = "ferry-resume-send"
    const val WORK_NOW = "ferry-resume-send-now"

    fun schedule(ctx: Context) {
        if (AppGraph.isTv) return
        val c = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .build()
        val req = PeriodicWorkRequestBuilder<ResumeSendWorker>(15, TimeUnit.MINUTES).setConstraints(c).build()
        try {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
            AppGraph.log("queue", "periodic check enqueued")
        } catch (e: Exception) {
            AppGraph.log("queue", "enqueue failed: $e")
        }
    }

    fun cancel(ctx: Context) {
        try {
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK)
        } catch (e: Exception) {
            AppGraph.log("queue", "cancel failed: $e")
        }
    }

    /** Debug trigger (CP113): one run now, without constraints (the staged CI job; never in release behaviour). */
    fun runOnceNow(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            WORK_NOW, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<ResumeSendWorker>().build(),
        )
    }

    /** C12/D2: opening Ferry re-arms the checks of a queue that is still waiting. */
    fun rearmOnOpen(ctx: Context) {
        if (AppGraph.isTv) return
        val waiting = AppGraph.sendQueues.read().filterValues { it.sendable.isNotEmpty() }.keys
        if (waiting.isEmpty()) return
        for (k in waiting) {
            if (AppGraph.sendQueues.waits.stopped(k)) AppGraph.log("queue", "checks re-armed on app open")
            AppGraph.sendQueues.waits.arm(k, System.currentTimeMillis())
        }
        schedule(ctx)
    }
}
