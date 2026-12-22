package app.ferry.service

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.ferry.AppGraph
import app.ferry.DeviceMode
import app.ferry.FerryApp
import app.ferry.R
import app.ferry.core.cast.FrontRules
import app.ferry.ui.tv.CastReceiverHost

/**
 * TV standby listener (M201, M243; design §5.4; plan Ph29c): a foreground service of type `specialUse` that holds
 * the cast receiver (TCP 8766 control server + UDP discovery, [CastReceiverHost.hold]) from the first time Ferry is
 * opened on the TV (or the TV's boot, M243) until the process dies, so the phone can send `front` while Ferry is not
 * on the screen. TV only (never on a phone, never under the debug layout override); no wake lock (the stick is
 * mains-powered). Off when the TV Settings switch "Let my phone open Ferry on this TV" is off. Logged
 * `standby state=start|stop reason=activity|boot|blocked|switch`.
 */
class TvStandbyService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val reason = intent?.getStringExtra(EXTRA_REASON) ?: "restart"
        if (!goForeground()) {
            AppGraph.event("standby", "state" to "start", "reason" to "blocked")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            CastReceiverHost.hold(this, CastReceiverHost.HOLDER_STANDBY)
            AppGraph.event("standby", "state" to "start", "reason" to reason)
        }
        return START_NOT_STICKY // M243: nothing is retried in a loop
    }

    override fun onDestroy() {
        if (running) {
            running = false
            CastReceiverHost.release(CastReceiverHost.HOLDER_STANDBY)
            AppGraph.event("standby", "state" to "stop", "reason" to stopReason)
        }
        super.onDestroy()
    }

    private fun goForeground(): Boolean = try {
        val n = NotificationCompat.Builder(this, FerryApp.CH_STANDBY)
            .setSmallIcon(R.drawable.ic_stat_cast)
            .setContentTitle(getString(R.string.standby_notification))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifications.ID_STANDBY, n, type)
        true
    } catch (e: Exception) { // e.g. a start from the background the system refuses
        AppGraph.log("cast", "standby: startForeground failed: $e")
        false
    }

    companion object {
        const val EXTRA_REASON = "reason"

        /** The service holds the receiver (tests: `StandbySwitchTest`). */
        @Volatile var running = false
            private set

        @Volatile private var stopReason = "process"

        fun start(ctx: Context, reason: String) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, TvStandbyService::class.java).putExtra(EXTRA_REASON, reason))
            } catch (e: Exception) { // Fire OS / Android refused the start (background start limits): logged, no retry
                AppGraph.log("cast", "standby: start refused: $e")
                AppGraph.event("standby", "state" to "start", "reason" to "blocked")
            }
        }

        fun stop(ctx: Context, reason: String) {
            stopReason = reason
            ctx.stopService(Intent(ctx, TvStandbyService::class.java))
        }
    }
}

/** When the listener starts and stops (M201/M243); [realTv] = a TV by its own features, not the debug override. */
object TvStandbyServiceStarter {
    fun realTv(ctx: Context): Boolean = DeviceMode.isTv(ctx, null)

    /** The activity came on screen: remember that Ferry was opened here (M243) and start the listener. */
    fun onActivityStart(ctx: Context) {
        if (!AppGraph.isTv || !realTv(ctx)) return
        AppGraph.prefs.tvOpenedOnce = true
        if (FrontRules.standby(true, AppGraph.prefs.tvStandby) && !TvStandbyService.running) {
            TvStandbyService.start(ctx, "activity")
        }
    }

    /** TV Settings switch "Let my phone open Ferry on this TV" (M243). */
    fun setSwitch(ctx: Context, on: Boolean) {
        AppGraph.prefs.tvStandby = on
        if (on) {
            if (realTv(ctx) && !TvStandbyService.running) TvStandbyService.start(ctx, "switch")
        } else {
            TvStandbyService.stop(ctx, "switch")
        }
    }
}

/** M243: `BOOT_COMPLETED` starts the listener on a TV where Ferry was opened once and the switch is on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = AppGraph.prefs
        val tv = TvStandbyServiceStarter.realTv(context)
        if (FrontRules.startOnBoot(tv, prefs.tvOpenedOnce, prefs.tvStandby)) {
            AppGraph.isTv = true // no activity yet: the TV's name chain and `device_type "tv"` (MainActivity sets it later too)
            AppGraph.names.refresh()
            TvStandbyService.start(context, "boot")
        }
    }
}
