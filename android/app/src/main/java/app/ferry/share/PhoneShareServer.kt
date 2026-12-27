package app.ferry.share

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.view.WindowManager
import app.ferry.AppGraph
import app.ferry.BuildConfig
import app.ferry.core.Limits23
import app.ferry.core.discovery.DatagramTransport
import app.ferry.core.discovery.DiscoveryCodec
import app.ferry.core.discovery.DiscoveryResponder
import app.ferry.core.fs.FsRoutes
import app.ferry.core.fs.RecvEvent
import app.ferry.core.fs.ShareEvents
import app.ferry.core.fs.ShareGate
import app.ferry.core.fs.Work
import app.ferry.core.http.HttpRequest
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.model.DiscoveryReply
import app.ferry.core.model.PcCaps
import app.ferry.core.model.PcInfo
import app.ferry.core.model.ReceivedItem
import app.ferry.service.Notifications
import app.ferry.service.TransferService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

sealed interface ShareState {
    object Off : ShareState
    data class Open(val port: Int) : ShareState
    object Closing : ShareState
}

/**
 * 2.3 (B3 to B5, design §3): while Ferry is open, other devices of the home network can look at this phone's photos and Downloads and send
 * files to it: [FsRoutes] on TCP 8766 (or the next free port up to 8775) and the answer to searches on UDP 8765. When it is
 * open says [ShareLifecycle]; what arrived, [ReceiveNotices]. There is no way in to change or delete anything (rule 0).
 *
 * Sockets, times and the service are looked after on one thread, once a second while the server runs. The gate and the events
 * are called by the server's threads.
 *
 * CP311: one answer to searches per process. While this phone plays the TV (debug), 8766 and the searches are the receiver's.
 */
class PhoneShareServer(private val app: Context) : ShareGate, ShareEvents {
    val rule = ShareLifecycle { SystemClock.elapsedRealtime() }
    private val board = ReceiveNotices { SystemClock.elapsedRealtime() }

    private val _state = MutableStateFlow<ShareState>(ShareState.Off)
    val state: StateFlow<ShareState> get() = _state
    private val _notices = MutableStateFlow<List<ReceiveNotices.Notice>>(emptyList())
    /** What the bar shows, newest last. */
    val notices: StateFlow<List<ReceiveNotices.Notice>> get() = _notices

    /** `TransferService` stays for it. */
    val busy: Boolean get() = board.receiving || rule.serving

    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ferry-share").apply { isDaemon = true } }
    /** The gallery may need a moment for a new file's address; that must not hold up the sender. */
    private val lister = Executors.newSingleThreadExecutor { r -> Thread(r, "ferry-received").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    private var activity = WeakReference<Activity>(null)
    @Volatile private var why = "left"

    private var server: MiniHttpServer? = null // worker thread only (all below)
    private var port = 0
    private var responder: DiscoveryResponder? = null
    private var lock: WifiManager.MulticastLock? = null
    private var networkWatch: Job? = null
    private var ticker: ScheduledFuture<*>? = null
    private var phase = ShareLifecycle.Phase.Off
    private var screenKept = false

    private val photos = PhotosSource(app)
    private val downloads = DownloadsAccess.source(app)
    private val routes = FsRoutes(::info, { listOf(photos, downloads) }, { DownloadsAccess.first(photos.note(), DownloadsAccess.note(app)) }, PublicReceiver(app) { m, placed, place, uri ->
        lister.execute {
            AppGraph.received.add(ReceivedItem(placed.name, m.size, m.fromName, place.relativePath, uri(), System.currentTimeMillis()))
        }
    }, this, this)

    // ------------------------------------------------------------------ the activity (main thread)

    /** Ferry is on the screen; does nothing before the first setup is through. */
    fun open(a: Activity) {
        if (AppGraph.isTv || !AppGraph.prefs.welcomeDone) return
        val another = activity.get() !== a
        activity = WeakReference(a)
        rule.started()
        if (_notices.value.isNotEmpty()) Notifications.cancelReceived(app) // the bar says the same
        onWorker {
            if (another) screenKept = false
            up()
            tick()
        }
    }

    fun closing() {
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        why = if (pm.isInteractive) "left" else "screen_off"
        rule.stopped()
    }

    /** CP311: 8766 is needed by the receiver; comes back when the socket is closed. */
    fun giveWay() {
        worker.submit(Runnable { if (server != null && port == Limits23.PHONE_PORT) down() }).get(5, TimeUnit.SECONDS)
    }

    /** He has opened the list, or closed the line of [from]. */
    fun seen(from: String? = null) {
        board.seen(from)
        _notices.value = board.list()
        Notifications.cancelReceived(app)
    }

    // ------------------------------------------------------------------ the server's threads

    override fun allow(req: HttpRequest, what: Work): Boolean = rule.allow(req.remoteIp, what, FsRoutes.batch(req))

    override fun ended(req: HttpRequest, what: Work) = rule.ended(req.remoteIp, what)

    override fun used(ip: String) {}

    override fun serving(n: Int) {
        if (n == 1 && !screenKept) onWorker(::tick)
    }

    override fun sends(ip: String, size: Long) {
        rule.sends(size)
        if (size > Limits23.SERVICE_FROM_BYTES && !TransferService.alive) onWorker(::tick)
    }

    override fun recv(e: RecvEvent) {
        val begins = board.recv(e)
        _notices.value = board.list()
        val from = e.file.fromType.ifEmpty { "unknown" }
        if (begins) AppGraph.event("recv", "event" to "start", "from" to from, "n" to e.file.batch?.substringAfterLast(';'))
        if (e.error != null) AppGraph.event("recv", "event" to "failed", "from" to from, "reason" to e.error)
        if (begins || !TransferService.alive && e.placed == null && e.error == null && e.bytes == 0L) onWorker(::tick)
    }

    /** `info`; also asked for the id before every arriving file. */
    private fun info() = PcInfo(
        app = "ferry", protocol = 2, version = BuildConfig.VERSION_NAME, name = AppGraph.deviceName, deviceType = "phone",
        capabilities = listOf(PcCaps.FS, PcCaps.UPLOAD, PcCaps.SHA256_TRAILER), freeBytes = free(), id = AppGraph.prefs.deviceId,
    )

    @Suppress("DEPRECATION")
    private fun free(): Long? = try {
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    } catch (e: IllegalArgumentException) {
        null
    }

    // ------------------------------------------------------------------ the worker

    private fun onWorker(block: () -> Unit) = worker.execute {
        try {
            block()
        } catch (e: Exception) {
            log("$e")
        }
    }

    private fun tick() {
        if (server == null) return
        val p = rule.step()
        if (p != phase) moved(phase, p)
        phase = p
        for (e in board.step(if (p == ShareLifecycle.Phase.Closing) rule.lastMs else ReceiveNotices.QUIET_MS)) {
            if (e.files > 0) AppGraph.event("recv", "event" to "done", "from" to e.notice.type.ifEmpty { "unknown" }, "n" to e.files,
                "ms" to e.ms, "date_kept" to if (e.datesKept) "yes" else "no")
            if (e.notice.arrived > 0 && !rule.inFront) Notifications.postReceived(app, e.notice)
        }
        _notices.value = board.list()
        // Only from the visible screen: Android refuses it later, and what runs goes on without it as long as the process lives.
        if (busy && !TransferService.alive && rule.inFront) try {
            app.startService(Intent(app, TransferService::class.java).setAction(TransferService.ACTION_SHARE))
        } catch (e: Exception) {
            log("no service: $e")
        }
        keepScreen(rule.screenOn)
    }

    private fun moved(from: ShareLifecycle.Phase, to: ShareLifecycle.Phase) {
        if (from == ShareLifecycle.Phase.Open) {
            AppGraph.event("peer.serve", "event" to "closed", "why" to why, "in_use" to if (rule.inUse) "yes" else "no")
        }
        when (to) {
            ShareLifecycle.Phase.Open -> AppGraph.event("peer.serve", "event" to "open")
            ShareLifecycle.Phase.Closing -> {
                responder?.close()
                responder = null
                _state.value = ShareState.Closing
            }
            ShareLifecycle.Phase.Off -> {
                if (rule.finished > 0) AppGraph.event("peer.serve", "event" to "finish", "n" to rule.finished)
                down()
            }
        }
    }

    /** H242. The window belongs to the activity: a new one starts without it. */
    private fun keepScreen(on: Boolean) {
        if (on == screenKept) return
        screenKept = on
        main.post {
            val w = activity.get()?.window ?: return@post
            if (on) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun up() {
        if (server == null) {
            val home = AppGraph.homeNetworks
            home.acquire()
            val first = Limits23.PHONE_PORT + if (AppGraph.castReceiverOn) 1 else 0
            val s = MiniHttpServer(first, portFallback = Limits23.PHONE_PORT_LAST - first, peerFilter = home::decide,
                onRefused = home.refusedBy("share"), log = ::log)
            routes.install(s)
            try {
                port = s.start()
            } catch (e: Exception) {
                s.close()
                home.release()
                log("can't answer other devices: $e")
                return
            }
            server = s
            lock = try {
                (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("Ferry:share").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (e: Exception) {
                log("multicast lock not taken: $e")
                null
            }
            // As on the TV (audit O9): after a router restart the discovery socket belongs to a network that is gone.
            networkWatch = AppGraph.scope.launch {
                AppGraph.network.chosen.map { it?.network }.distinctUntilChanged().drop(1).collect {
                    onWorker {
                        if (responder != null) {
                            responder?.close()
                            responder = answerSearches()
                        }
                    }
                }
            }
            ticker = worker.scheduleWithFixedDelay({
                try {
                    tick()
                } catch (e: Exception) {
                    log("$e")
                }
            }, 1, 1, TimeUnit.SECONDS)
        }
        if (responder == null && !AppGraph.castReceiverOn) responder = answerSearches()
        _state.value = ShareState.Open(port)
        log("answering: tcp $port, udp ${if (responder != null) DiscoveryCodec.PORT else "-"}")
    }

    private fun answerSearches(): DiscoveryResponder? = try {
        val answerPort = port
        DiscoveryResponder(
            DatagramTransport(DiscoveryCodec.PORT, binder = AppGraph.network::bindDatagram),
            identity = {
                DiscoveryReply(name = AppGraph.deviceName, deviceType = "phone", port = answerPort, version = BuildConfig.VERSION_NAME,
                    id = AppGraph.prefs.deviceId)
            },
            log = ::log,
            peerFilter = AppGraph.homeNetworks::decide,
            onRefused = AppGraph.homeNetworks.refusedBy("discovery"),
        ).also { it.start() }
    } catch (e: Exception) { // somebody else has the port: devices that know the address still find it
        log("no answer to searches (UDP ${DiscoveryCodec.PORT}): $e")
        null
    }

    private fun down() {
        ticker?.cancel(false)
        ticker = null
        networkWatch?.cancel()
        networkWatch = null
        responder?.close()
        responder = null
        if (server != null) AppGraph.homeNetworks.release()
        server?.close()
        server = null
        try {
            lock?.release()
        } catch (e: Exception) {
            // not held any more
        }
        lock = null
        port = 0
        _state.value = ShareState.Off
        log("not answering any more")
    }

    private fun log(msg: String) = AppGraph.log("share", msg)
}
