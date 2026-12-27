package app.ferry.share

import android.os.SystemClock
import app.ferry.AppGraph
import app.ferry.BuildConfig
import app.ferry.core.cast.ReceivedFiles
import app.ferry.core.cast.ReceivedPlace
import app.ferry.core.fs.FsRoutes
import app.ferry.core.fs.RecvEvent
import app.ferry.core.fs.ShareEvents
import app.ferry.core.fs.ShareGate
import app.ferry.core.fs.Work
import app.ferry.core.http.HttpRequest
import app.ferry.core.model.PcCaps
import app.ferry.core.model.PcInfo
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.TvCopy
import app.ferry.ui.tv.TvPictures
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * 2.3 Ph53 (design §4.1, B8): other devices look at what was copied to this TV and send files to it, on the receiver's own server
 * (8766), also in standby: it only reads and stores there and shows nothing. Nothing that arrives is opened or installed by itself
 * (rule 0, clause 9), and there is no way in to change or delete anything.
 */
object TvShare : ShareGate, ShareEvents {
    /** The bar "From <device>: <name>"; [id] = a new one for every file. */
    class Arrived(val id: Int, val from: String, val name: String)

    val arrived = MutableStateFlow<Arrived?>(null)

    private val ids = AtomicInteger()
    private val board = ReceiveNotices { SystemClock.elapsedRealtime() }

    val place by lazy {
        ReceivedPlace(ReceivedFiles.dir(AppGraph.app.filesDir), picture = TvPictures::jpeg) { m, f ->
            TvCopy.kept.update { it + 1 } // the row reads the folder again
            if (CastReceiverHost.inFront) arrived.value = Arrived(ids.incrementAndGet(), m.fromName, f.name)
        }
    }

    fun routes() = FsRoutes(::info, { listOf(place) }, { null }, place, this, this)

    private fun info() = PcInfo(
        app = "ferry", protocol = 2, version = BuildConfig.VERSION_NAME, name = AppGraph.deviceName, deviceType = "tv",
        capabilities = listOf(PcCaps.FS, PcCaps.UPLOAD, PcCaps.SHA256_TRAILER), freeBytes = AppGraph.app.filesDir.usableSpace, id = AppGraph.prefs.deviceId,
    )

    /** While the server is up it takes everything: the TV has no "closed". */
    override fun allow(req: HttpRequest, what: Work) = true
    override fun used(ip: String) {}

    @Volatile private var running = 0
    override fun serving(n: Int) { running = n }
    val inUse: Boolean get() = running > 0

    override fun recv(e: RecvEvent) {
        val from = e.file.fromType.ifEmpty { "unknown" }
        if (board.recv(e)) {
            AppGraph.event("recv", "event" to "start", "from" to from, "n" to e.file.batch?.substringAfterLast(';'))
            AppGraph.scope.launch { follow() }
        }
        if (e.error != null) AppGraph.event("recv", "event" to "failed", "from" to from, "reason" to e.error)
    }

    /** Until every sender has stopped: `recv event=done`, one line per sender. */
    private suspend fun follow() {
        while (board.receiving) {
            delay(1_000)
            for (d in board.step(ReceiveNotices.QUIET_MS)) if (d.files > 0) {
                AppGraph.event("recv", "event" to "done", "from" to d.notice.type.ifEmpty { "unknown" }, "n" to d.files, "ms" to d.ms, "date_kept" to if (d.datesKept) "yes" else "no")
            }
        }
    }
}
