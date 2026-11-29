package app.ferry.ui.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import app.ferry.core.model.ControlRequest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Commands for the screen on the TV (design §1.4, plan CP118) [H64]: the phone's seek_to / zoom / shuffle / date_line
 * / interval / playback actions go through one flow that the **visible** screen collects (cast screens and, from 2.1,
 * the outbox player and viewer). While shown, a screen registers the actions it takes ([Accept]), so the receiver can
 * answer `ignored:<why>` at once when nothing on screen takes an action.
 */
object ControlBus {
    private val flow = MutableSharedFlow<ControlRequest>(extraBufferCapacity = 16)
    val requests: SharedFlow<ControlRequest> = flow

    private class Reg(val actions: Set<String>)
    private val regs = CopyOnWriteArrayList<Reg>()

    /** Does any screen on show take [action]? (server threads) */
    fun accepts(action: String): Boolean = regs.any { action in it.actions }

    /** Hands [c] to the screen; false if the buffer is full. */
    fun offer(c: ControlRequest): Boolean = flow.tryEmit(c)

    @Composable
    fun Accept(vararg actions: String) {
        val set = actions.toSet()
        DisposableEffect(set) {
            val r = Reg(set)
            regs += r
            onDispose { regs -= r }
        }
    }

    /** The playback actions of the player (outbox and cast). */
    val PLAYER = arrayOf(ControlRequest.TOGGLE, ControlRequest.PLAY, ControlRequest.PAUSE, ControlRequest.SEEK, ControlRequest.SEEK_TO)

    /** The viewer / slideshow (outbox and cast); shuffle and date_line are stored for Ph17b. */
    val VIEWER = arrayOf(
        ControlRequest.TOGGLE, ControlRequest.PLAY, ControlRequest.PAUSE, ControlRequest.NEXT, ControlRequest.PREV,
        ControlRequest.INTERVAL, ControlRequest.SHUFFLE, ControlRequest.DATE_LINE,
    )
}
