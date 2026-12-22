package app.ferry.ui.tv

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import app.ferry.AppGraph
import app.ferry.MainActivity
import app.ferry.core.cast.FrontRules
import app.ferry.core.model.ControlResult

/**
 * `POST control {action:"front"}` on the TV (R25; design §5.4, M201, M242; plan Ph29c). Called on a server thread
 * (the standby listener answers it even when Ferry is not on the screen). Ferry resumed → ok at once. Else
 * `startActivity(MainActivity, NEW_TASK | REORDER_TO_FRONT | SINGLE_TOP)` and wait up to [FrontRules.checkMs] (debug
 * `FRONT_CHECK_MS`, CP223) for the activity to resume → ok / blocked. API ≤ 28 has no background-start limit; on
 * API ≥ 29 the start is allowed when `Settings.canDrawOverlays()` (nothing is ever drawn over other apps).
 * Logged `front result= api= overlay= ms=`; `blocked` also `remote_needed reason=overlay_perm` (M242: the phone
 * shows the remote steps). Answer: ok = applied (200), blocked / slow (B7: nothing blocks, it only takes longer) = `ignored:blocked` / `ignored:slow` (409).
 */
object TvFront {
    const val BLOCKED = FrontRules.BLOCKED

    /** CP223 debug hook: the check time (0 = [FrontRules.CHECK_MS]). */
    @Volatile var debugCheckMs = 0L

    fun front(): ControlResult {
        val t0 = SystemClock.elapsedRealtime()
        val app = AppGraph.app
        val overlay = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(app)
        var ok = CastReceiverHost.resumed
        if (!ok) {
            try {
                app.startActivity(
                    Intent(app, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    ),
                )
                val limit = debugCheckMs.takeIf { it > 0 } ?: FrontRules.checkMs(Build.VERSION.SDK_INT, overlay)
                while (!CastReceiverHost.resumed && SystemClock.elapsedRealtime() - t0 < limit) Thread.sleep(100)
                ok = CastReceiverHost.resumed
            } catch (e: Exception) {
                AppGraph.log("cast", "front: startActivity refused: $e")
            }
        }
        val result = FrontRules.result(ok, Build.VERSION.SDK_INT)
        AppGraph.event("front", "result" to result, "api" to Build.VERSION.SDK_INT, "overlay" to overlay,
            "ms" to SystemClock.elapsedRealtime() - t0)
        if (result == BLOCKED) AppGraph.event("remote_needed", "reason" to "overlay_perm")
        return if (ok) ControlResult.APPLIED else ControlResult.ignored(result)
    }
}
