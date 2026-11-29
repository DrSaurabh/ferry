package app.ferry.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.ferry.AppGraph
import app.ferry.queue.ResumeScheduler

/**
 * Debug-only (CP113 [PS1]): `am broadcast -n app.ferry/.debug.ResumeWorkReceiver -a app.ferry.debug.RUN_RESUME_WORK`
 * cold-starts the killed process and runs [app.ferry.queue.ResumeSendWorker] once now — the staged CI job's trigger,
 * because `am instrument` force-stops the package and so cancels its JobScheduler jobs.
 */
class ResumeWorkReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        AppGraph.log("queue", "debug: run the resume check now")
        ResumeScheduler.runOnceNow(ctx.applicationContext)
    }
}
