package app.ferry.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import app.ferry.AppGraph
import app.ferry.BuildConfig
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.queue.HandOver
import app.ferry.queue.ResumeScheduler
import app.ferry.core.FerryJson
import app.ferry.core.queue.QueueFiles
import app.ferry.core.model.OutFile
import kotlinx.serialization.builtins.ListSerializer
import app.ferry.core.upload.Phase
import app.ferry.core.upload.StopReason
import app.ferry.media.UploadItemFactory
import app.ferry.send.SendRuns
import app.ferry.ui.common.TransferMath
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Foreground service, type `dataSync` (design §3.4, plan §4.4): keeps the process alive while [SendRuns] uploads,
 * holds the locks, shows the progress notification (≤ 1 update/s) and keeps the interrupted-transfer marker [A8].
 *
 * - Started only from a visible screen or a notification action [A6]; `START_NOT_STICKY` (the queue is in memory
 *   [H16]); a null intent stops at once.
 * - Idle → `stopSelfResult(newest start id)` through [StopDecision] [PB10]; only when that succeeded: foreground
 *   removed, then the Results notification. Work that arrives late is never dropped.
 * - `onTimeout` (Android 15 `dataSync` limit) → remaining files "Not sent: time limit", stop at once [A6].
 * - Destroyed while files are still going (user stopped it) → Cancel, not a crash [A6].
 * - Ph7: also runs the outbox downloads ([Downloads], `ACTION_DOWNLOAD` with the files as JSON,
 *   `ACTION_CANCEL_DOWNLOADS`); the service is busy while either queue has work. The Results notification is about
 *   uploads only, and only when uploads ran in this service's lifetime.
 * - 2.3 Ph47: stays while another device sends to this phone or loads bigger files from it (`ACTION_SHARE`, `PhoneShareServer`).
 */
class TransferService : Service() {
    private val decision = StopDecision()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var locks: TransferLocks
    private var ticker: Job? = null
    /** Ph15 (M5): when the engine started waiting for the PC in this service (0 = not waiting). */
    private var waitStart = 0L
    /** 2.3: … and which run that was. */
    private var waitRun = 0L
    private var stopping = false
    /** Sends that had ended when this service began (else their summaries would be posted again at the stop). */
    private var endedBefore = 0L
    private val t get() = AppGraph.transfers
    private val d get() = AppGraph.downloads
    private val share get() = AppGraph.share
    /** 2.3: also while files come in or go out to another device. */
    private val busy get() = t.busy || d.busy || share.busy

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        alive = true
        locks = TransferLocks(this, "transfer")
        endedBefore = t.runs.value.maxOfOrNull { it.ended } ?: 0
        AppGraph.event("svc.start", "name" to "transfer")
        ticker = t.scope.launch { tick() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        decision.started(startId) { handle(intent) }
        if (share.busy || TransferLockRule.wantLocks(t.busy, t.state.value?.phase, d.busy)) locks.acquire(t.scope)
        main.post { maybeStop() }
        return START_NOT_STICKY
    }

    private fun handle(i: Intent) {
        AppGraph.log("transfer", "service: ${i.action}")
        val run = i.getLongExtra(EXTRA_RUN, 0)
        when (i.action) {
            ACTION_SEND_PICKS -> {
                val h = t.take(i.getLongExtra(EXTRA_TOKEN, -1))
                if (h == null) AppGraph.log("transfer", "hand-over not found (process restarted?)") else t.add(h.items, h.target, h.dest)
            }
            ACTION_SEND_ANYWAY -> t.sendAnyway(run, i.getLongArrayExtra(EXTRA_IDS)?.toList() ?: emptyList())
            ACTION_SEND_TO_INBOX -> t.sendToInbox(run, i.getLongArrayExtra(EXTRA_IDS)?.toList() ?: emptyList())
            ACTION_RETRY -> t.retry(run)
            ACTION_CANCEL -> t.cancel(run)
            // Ph15: Cancel on the waiting notification / the Send tab's banner: that one queue goes.
            ACTION_CANCEL_QUEUE -> i.getStringArrayExtra(EXTRA_QUEUES)?.forEach(t::cancelQueue)
            ACTION_RESUME -> { // Ph15 (M5): the saved queues from the worker, tap-to-send or the app
                val src = i.getStringExtra(EXTRA_SRC) ?: "app"
                val files = i.getStringArrayExtra(EXTRA_QUEUES)?.toList() ?: AppGraph.sendQueues.read().keys.toList()
                if (!t.resumeQueues(files, src)) AppGraph.log("transfer", "resume ($src): nothing to send or already sending")
            }
            ACTION_DOWNLOAD -> {
                val files = try {
                    FerryJson.decodeFromString(ListSerializer(OutFile.serializer()), i.getStringExtra(EXTRA_FILES) ?: "[]")
                } catch (e: IllegalArgumentException) {
                    AppGraph.log("transfer", "bad download list: $e")
                    emptyList()
                }
                val from = i.getStringExtra(EXTRA_DEVICE)?.let { runCatching { FerryJson.decodeFromString(DeviceKey.serializer(), it) }.getOrNull() }
                if (from == null) AppGraph.log("transfer", "download without a device: ignored") else d.enqueue(files, from)
            }
            ACTION_SAVE_FS -> { // 2.2 Save to phone from the PC explorer (Ph27a): files + their PC locations
                val list = try {
                    FerryJson.decodeFromString(ListSerializer(app.ferry.core.fs.FsSaveItem.serializer()), i.getStringExtra(EXTRA_FILES) ?: "[]")
                } catch (e: IllegalArgumentException) {
                    AppGraph.log("transfer", "bad save list: $e")
                    emptyList()
                }
                d.enqueueFs(list)
            }
            ACTION_CANCEL_DOWNLOADS -> {
                val id = i.getIntExtra(EXTRA_FILE_ID, -1)
                if (id >= 0) d.cancel(id) else d.cancelAll()
            }
            ACTION_SHARE -> Unit // 2.3: PhoneShareServer does the work; here it only stays alive
            else -> AppGraph.log("transfer", "ignored ${i.action}")
        }
    }

    private fun goForeground() {
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            ServiceCompat.startForeground(this, Notifications.ID_PROGRESS, currentNotification(), type)
        } catch (e: Exception) { // e.g. not allowed from the background: the work still runs while the process lives
            AppGraph.log("transfer", "startForeground failed: $e")
        }
    }

    /** Once a second: locks, progress notification, interrupted marker (every 5 s), idle check. */
    private suspend fun tick() {
        var n = 0
        var shown: Any? = null
        var downloadWait = 0L // since when the download waits for the PC (0 = it does not)
        while (true) {
            delay(1_000)
            n++
            val s = t.state.value
            val uploading = t.busy
            // A phone or TV has no queue: its run ends by itself (design §1.7).
            if (uploading && s?.phase == Phase.WaitingForPc && s.deviceType == Device.PC) {
                val run = SendRuns.front(t.runs.value)?.id ?: 0
                if (waitStart == 0L || run != waitRun) waitStart = System.currentTimeMillis()
                waitRun = run
                if (System.currentTimeMillis() - waitStart >= waitLimitMs()) {
                    waitStart = 0L
                    handOver("wait_limit")
                }
            } else {
                waitStart = 0L
            }
            if (busy) {
                // A7 (CO7): no wake/Wi-Fi lock while the send only waits for the PC.
                if (!d.waitingForPc.value) downloadWait = 0L else if (downloadWait == 0L) downloadWait = System.currentTimeMillis()
                if (share.busy || TransferLockRule.wantLocks(uploading, s?.phase, d.busy, TransferLockRule.longWait(downloadWait, System.currentTimeMillis()))) locks.acquire(t.scope) else locks.release()
                // Uploads first; while only downloads run, the notification shows them (Ph7).
                val shownNow: Any? = if (uploading) s else if (d.busy) d.state.value else share.notices.value
                if (shownNow !== shown && !stopping) {
                    Notifications.notifyProgress(this, currentNotification())
                    shown = shownNow
                }
                if (uploading && n % 5 == 0) AppGraph.prefs.interruptedCount = SendRuns.remaining(s)
            } else {
                main.post { maybeStop() }
            }
        }
    }

    private fun maybeStop() {
        if (stopping) return
        val id = decision.stopId { !busy } ?: return
        if (!stopSelfResult(id)) return // a newer start arrived: carry on [PB10]
        stopping = true
        locks.release()
        AppGraph.prefs.interruptedCount = 0
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        val ended = t.runs.value.filter { it.ended > endedBefore }.sortedBy { it.ended }
        AppGraph.log("transfer", "service stopped: ${ended.lastOrNull()?.engine?.summary}")
        AppGraph.event("svc.stop", "name" to "transfer", "reason" to "idle")
        // Ph15 (M5): what waits for the background check.
        ended.lastOrNull { it.engine?.phase == Phase.Queued }?.let { r ->
            Notifications.postQueued(this, r.target.key.name.ifBlank { null }, QueueFiles.fileKey(r.target.key))
        }
        // One result is shown: of several sends the last one that has something left over, else the last one.
        val results = ended.filter { r -> r.engine?.phase == Phase.Finished && r.engine.summary?.let { it.stop != StopReason.Cancelled } == true }
        (results.lastOrNull { r -> r.engine?.summary?.let { TransferMath.retryable(it) > 0 } == true } ?: results.lastOrNull())?.let { r ->
            val s = r.engine
            if (s?.summary != null) Notifications.postResults(this, s.summary!!, s.pcName ?: getString(app.ferry.R.string.your_pc), s.deviceType, r.id)
        }
        File(cacheDir, UploadItemFactory.SHARE_CACHE).listFiles()?.forEach { it.delete() }
    }

    override fun onTimeout(startId: Int, fgsType: Int) { // API 35: the dataSync daily limit [A6] [PR15]
        AppGraph.log("transfer", "dataSync time limit reached")
        AppGraph.event("svc.stop", "name" to "transfer", "reason" to "time_limit")
        // Ph15 (M14): the rest is saved and the periodic check resumes it (same hand-over as M5).
        t.endLine() // nothing in line may start any more
        if (!handOver("time_limit")) t.stopForTimeLimit()
        d.cancelAll()
        stopSelf()
    }

    /** M5/M14 hand-over: engine → Queued, queue saved, periodic check enqueued; the idle check then stops us. */
    private fun handOver(why: String): Boolean = HandOver(
        stopEngine = { t.handOver() },
        saveQueue = { t.saveQueue() },
        schedule = {
            ResumeScheduler.schedule(this)
        },
        log = { AppGraph.log("transfer", it) },
    ).run(why)

    /** 10 min (M5); the debug-only `app.ferry.debug.WAIT_LIMIT_MS` extra shortens it for the staged CI job. */
    private fun waitLimitMs(): Long = AppGraph.debugWaitLimitMs.takeIf { BuildConfig.DEBUG && it > 0 } ?: WAIT_LIMIT_MS

    override fun onDestroy() {
        alive = false
        ticker?.cancel()
        if (t.busy) { // stopped by the user ("Active apps") or the system: Cancel, not a crash [A6]
            AppGraph.event("svc.stop", "name" to "transfer", "reason" to "destroyed_busy")
            t.endLine() // 2.3: what is in line for a PC waits on in its queue
            if (t.state.value?.phase == Phase.WaitingForPc && handOver("destroyed_waiting")) {
                AppGraph.log("transfer", "service destroyed while waiting for the PC: handed over") // Ph15 (M5)
            } else {
                AppGraph.log("transfer", "service destroyed while busy: cancel")
                t.cancel()
            }
        }
        if (d.busy) {
            AppGraph.log("transfer", "service destroyed while downloading: cancel")
            d.cancelAll()
        }
        locks.release()
        super.onDestroy()
    }

    /** Upload progress while uploads run, else the download progress (Ph7). */
    private fun currentNotification() =
        if (!t.busy && d.busy) Notifications.downloadProgress(this, d.state.value, d.device.takeIf { d.waitingForPc.value })
        else if (!t.busy && share.busy) Notifications.sharing(this, share.notices.value.lastOrNull { it.receiving })
        else SendRuns.front(t.runs.value).let { Notifications.progress(this, it?.engine, it?.id ?: 0) }

    companion object {
        /** 2.3: between `onCreate` and `onDestroy`. */
        @Volatile var alive = false
            private set
        /** 2.3 Ph47: files come in from another device or go out to it. */
        const val ACTION_SHARE = "app.ferry.action.SHARE"
        const val ACTION_DOWNLOAD = "app.ferry.action.DOWNLOAD"
        const val ACTION_SAVE_FS = "app.ferry.action.SAVE_FS"
        const val ACTION_CANCEL_DOWNLOADS = "app.ferry.action.CANCEL_DOWNLOADS"
        /** JSON list of `OutFile`s (plan §4.4). */
        const val EXTRA_FILES = "app.ferry.extra.FILES"
        /** 2.3 (rule 0): whose files they are, JSON `DeviceKey` (in [ACTION_SAVE_FS] every file says it itself). */
        const val EXTRA_DEVICE = "app.ferry.extra.DEVICE"
        /** One outbox id to cancel; absent = all. */
        const val EXTRA_FILE_ID = "app.ferry.extra.FILE_ID"
        const val ACTION_SEND_PICKS = "app.ferry.action.SEND_PICKS"
        const val ACTION_SEND_ANYWAY = "app.ferry.action.SEND_ANYWAY"
        /** 2.2 (M244(3)): re-send refused-program rows to the Ferry inbox ([EXTRA_IDS]). */
        const val ACTION_SEND_TO_INBOX = "app.ferry.action.SEND_TO_INBOX"
        const val ACTION_RETRY = "app.ferry.action.RETRY"
        const val ACTION_CANCEL = "app.ferry.action.CANCEL"
        /** Ph15: send the saved queues ([EXTRA_SRC] = worker | tap | app). */
        const val ACTION_RESUME = "app.ferry.action.RESUME"
        const val EXTRA_SRC = "app.ferry.extra.SRC"
        const val WAIT_LIMIT_MS = 10 * 60_000L
        const val EXTRA_TOKEN = "app.ferry.extra.TOKEN"
        /** 2.3: the run a Cancel, Retry … is for; 0 = the one in front. */
        const val EXTRA_RUN = "app.ferry.extra.RUN"
        /** 2.3: queue files by their key (`QueueFiles.fileKey`), for [ACTION_RESUME] (none = all) and [ACTION_CANCEL_QUEUE]. */
        const val EXTRA_QUEUES = "app.ferry.extra.QUEUES"
        const val ACTION_CANCEL_QUEUE = "app.ferry.action.CANCEL_QUEUE"
        const val EXTRA_IDS = "app.ferry.extra.IDS"
    }
}

