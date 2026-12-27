package app.ferry.delete

import app.ferry.core.device.BoundApi
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.core.net.HashWait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException

/**
 * 2.3 Ph52 (rule 0): the copies on **the PC of the send**, asked by its id ([key]), whichever PC is chosen now. It only asks for
 * checksums; nothing on a PC is ever changed. [open] before and [still] after a round of questions: the answers in between came
 * from that PC and no other.
 */
class PcCopies(private val key: DeviceKey, private val find: suspend (DeviceKey) -> BoundApi?) {
    @Volatile private var api: FerryApi? = null

    suspend fun open(): Boolean {
        api = null
        if (key.id == null) return false
        val b = find(key)?.takeIf { it.info.id == key.id && it.info.deviceType == Device.PC } ?: return false
        api = b.api
        return true
    }

    /** Does that PC still answer where the questions went? */
    suspend fun still(): Boolean {
        val a = api ?: return false
        repeat(2) { i ->
            try {
                return a.info().id == key.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (i == 0) delay(500)
            }
        }
        return false
    }

    /** [fresh]: the PC reads the file whatever it remembers. A connection that broke is tried once more if the PC is still there. */
    suspend fun sum(c: Candidate, fresh: Boolean): PcSays {
        val a = api ?: return PcSays.Gone
        var broken = 0
        var busy = 0
        while (true) {
            try {
                val h = HashWait.ask(c.size) { ms -> a.fsHash(c.loc, ms, fresh) } ?: return PcSays.No
                return PcSays.Has(Sum(h.sha256, h.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: FerryException.Busy) {
                if (++busy > 5) return PcSays.No
                delay(1_000)
            } catch (e: FerryException.Http) {
                return PcSays.No
            } catch (e: FerryException.BadReply) {
                return PcSays.No
            } catch (e: IOException) {
                if (!still()) return PcSays.Gone
                if (e is FerryException.Timeout && e.phase != "connect") return PcSays.Slow
                if (++broken > 1) return PcSays.No
            }
        }
    }
}
