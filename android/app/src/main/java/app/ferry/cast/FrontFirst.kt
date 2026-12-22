package app.ferry.cast

import android.os.SystemClock
import app.ferry.AppGraph
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.ControlV3
import app.ferry.core.cast.FrontRules
import app.ferry.core.model.ControlRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException

/**
 * M201 (Ph29c, design §5.4): before a cast or an `open`, a TV whose Ferry is not in front (`state.foreground:false`)
 * first gets `front`; the cast follows after `front=ok` and `state.foreground:true` (≤ 5 s). The cast sink is never
 * driven without an activity: if Ferry stays in the background the TV answers the cast with `409 not_in_front`.
 */
object FrontFirst {
    /** null = nothing to do (in front, an older TV, or no state); else the `front` result (ok/blocked/slow/no_answer). */
    suspend fun ensure(client: CastClient): String? {
        val st = try {
            client.stateV2()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return null
        }
        if (st.foreground != false) return null
        val t0 = SystemClock.elapsedRealtime()
        val result = try {
            when (ControlSender.send(client, ControlRequest(ControlV3.FRONT))) {
                CastClient.Answer.Applied -> FrontRules.OK
                CastClient.Answer.Ignored(FrontRules.BLOCKED) -> FrontRules.BLOCKED
                CastClient.Answer.Ignored(FrontRules.SLOW) -> FrontRules.SLOW
                else -> FrontRules.NO_ANSWER
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            FrontRules.NO_ANSWER
        }
        if (result == FrontRules.OK || result == FrontRules.SLOW) { // B7 (CO210): slow = it is on its way
            val t1 = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - t1 < FrontRules.FOREGROUND_WAIT_MS) {
                val fg = try { client.stateV2().foreground } catch (e: IOException) { null }
                if (fg != false) break
                delay(250)
            }
        }
        AppGraph.event("front", "result" to result, "ms" to SystemClock.elapsedRealtime() - t0)
        return result
    }
}
