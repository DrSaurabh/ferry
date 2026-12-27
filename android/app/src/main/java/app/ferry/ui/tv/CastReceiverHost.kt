package app.ferry.ui.tv

import android.app.Activity
import android.content.Context
import android.net.wifi.WifiManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.ferry.AppGraph
import app.ferry.BuildConfig
import app.ferry.core.cast.CastReceiverServer
import app.ferry.core.discovery.DatagramTransport
import app.ferry.core.discovery.DiscoveryCodec
import app.ferry.core.discovery.DiscoveryResponder
import app.ferry.core.model.DiscoveryReply
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.ferry.service.TvStandbyServiceStarter
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * Receiving casts (design §5.5, plan §4.4) [T5]. The receiver (TCP 8766 [CastReceiverServer] over [CastSinkImpl],
 * the UDP 8765 discovery responder as `device_type "tv"`, a `MulticastLock`) is held by its users ([hold] /
 * [release]): the activity between `onStart` and `onStop` [A10] [H14] (2.1), and — 2.2 Ph29c (M201) — the TV standby
 * listener `TvStandbyService`, which keeps it after Ferry leaves the screen so the phone can bring Ferry back to the
 * front. While Ferry is not in front ([inFront] false) the server answers `state` (`foreground:false`), `front` and, from 2.3,
 * `info`, `fs/…` and `upload` (`TvShare`); casts and other commands → 409 `not_in_front`. If UDP 8765 can't be bound (another app has it), that is logged and
 * the receiver still runs: the phone then finds the TV through its remembered address [A24].
 * Start and stop run in order on one background thread (sockets are not opened on the main thread).
 *
 * Installed in TV mode, and in phone mode only by the debug extra `app.ferry.debug.CAST_RECEIVER` [B27] (the
 * emulator loopback test; no standby listener there).
 */
class CastReceiverHost(activity: Activity) : DefaultLifecycleObserver {
    private val ref = WeakReference(activity)
    private val app = activity.applicationContext

    override fun onStart(owner: LifecycleOwner) {
        CastSinkImpl.activity = ref
        inFront = true
        hold(app, HOLDER_ACTIVITY)
        TvStandbyServiceStarter.onActivityStart(app)
    }

    override fun onResume(owner: LifecycleOwner) {
        resumed = true
    }

    override fun onPause(owner: LifecycleOwner) {
        resumed = false
    }

    override fun onStop(owner: LifecycleOwner) {
        inFront = false
        CastSinkImpl.stop("Ferry left the screen") // the phone sees "idle" and ends its session
        release(HOLDER_ACTIVITY)
    }

    companion object {
        const val PORT = 8766
        const val HOLDER_ACTIVITY = "activity"
        const val HOLDER_STANDBY = "standby"
        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "ferry-cast-receiver").apply { isDaemon = true } }

        private lateinit var app: Context
        private var server: CastReceiverServer? = null // worker thread only (all below)
        private var responder: DiscoveryResponder? = null
        private var lock: WifiManager.MulticastLock? = null
        private var port = PORT
        private var running = false
        private var networkWatch: Job? = null
        private val holders = HashSet<String>()

        /** M201: Ferry's activity is started on this device (the 2.1 lifetime of the receiver). */
        @Volatile var inFront = false
            private set

        /** Design §5.4: the activity is resumed (what the `front` answer checks). */
        @Volatile var resumed = false
            private set

        @Volatile private var serverUp = false

        /** True while the TCP receiver is up **and** Ferry is in front (tests: requests are then taken). */
        val listening: Boolean get() = serverUp && inFront

        /** True while the TCP receiver is up, whether or not Ferry is in front (the standby listener's tests). */
        val serverRunning: Boolean get() = serverUp

        /** [holder] needs the receiver (started if it was not running). */
        fun hold(ctx: Context, holder: String) {
            app = ctx.applicationContext
            worker.execute {
                holders += holder
                if (!running) startAll()
            }
        }

        /** [holder] no longer needs the receiver (stopped when nobody holds it). */
        fun release(holder: String) {
            worker.execute {
                holders -= holder
                if (holders.isEmpty() && running) stopAll()
            }
        }

        private fun startAll() {
            lock = try {
                (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("Ferry:cast").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (e: Exception) {
                log("multicast lock not taken: $e")
                null
            }
            port = PORT
            val home = AppGraph.homeNetworks
            home.acquire() // S1 (Ph21b): the receiver and the responder answer home peers only
            server = try {
                CastReceiverServer(
                    CastSinkImpl, PORT, { log(it) },
                    peerFilter = home::decide, onRefused = home.refusedBy("tv"),
                    inFront = { inFront },
                    routes = app.ferry.share.TvShare.routes(), // 2.3 Ph53: also in standby
                ).also { port = it.start() }
            } catch (e: Exception) {
                log("can't listen for casts on TCP $PORT: $e")
                null
            }
            responder = startResponder()
            running = true
            serverUp = server != null
            if (serverUp) AppGraph.event("peer.serve", "event" to "open")
            // Audit O9: the discovery socket is bound to the Wi-Fi network it was opened on. After the TV's Wi-Fi
            // reconnects (router restart) that binding is dead, so the responder is opened again on the new network;
            // otherwise the phone would not find this TV until Ferry is reopened.
            networkWatch = AppGraph.scope.launch {
                AppGraph.network.chosen.map { it?.network }.distinctUntilChanged().drop(1).collect {
                    worker.execute { restartResponder() }
                }
            }
            log("receiver on (${holders.joinToString()}): tcp ${if (server != null) port else "-"}, udp ${if (responder != null) DiscoveryCodec.PORT else "-"}")
        }

        private fun startResponder(): DiscoveryResponder? = try {
            val answerPort = port
            DiscoveryResponder(
                DatagramTransport(DiscoveryCodec.PORT, binder = AppGraph.network::bindDatagram),
                identity = { DiscoveryReply(name = AppGraph.deviceName, deviceType = "tv", port = answerPort, version = BuildConfig.VERSION_NAME, id = AppGraph.prefs.deviceId) },
                log = { log(it) },
                peerFilter = AppGraph.homeNetworks::decide,
                onRefused = AppGraph.homeNetworks.refusedBy("discovery"),
            ).also { it.start() }
        } catch (e: Exception) { // UDP 8765 taken: the phone falls back to the remembered TV or a typed address
            log("discovery responder not started (UDP ${DiscoveryCodec.PORT}): $e")
            null
        }

        /** The network changed while the receiver runs: the discovery socket again, on the new network (O9). */
        private fun restartResponder() {
            if (!running) return
            responder?.close()
            responder = startResponder()
            restarts++
            log("network changed: discovery responder ${if (responder != null) "restarted" else "not restarted"}")
        }

        private fun stopAll() {
            if (serverUp) AppGraph.event("peer.serve", "event" to "closed", "why" to "left", "in_use" to if (app.ferry.share.TvShare.inUse) "yes" else "no")
            networkWatch?.cancel()
            networkWatch = null
            if (running) AppGraph.homeNetworks.release()
            responder?.close()
            responder = null
            server?.close()
            server = null
            try {
                lock?.release()
            } catch (e: Exception) {
            }
            lock = null
            running = false
            serverUp = false
            log("receiver off")
        }

        private fun log(msg: String) = AppGraph.log("cast", msg)

        /** Tests only (Ph18 `ControllerTest`, R10): the TV's receiver goes away / comes back while Ferry stays on screen. */
        @androidx.annotation.VisibleForTesting
        fun stopForTest() {
            worker.execute { if (running) stopAll() }
        }

        @androidx.annotation.VisibleForTesting
        fun startForTest() {
            worker.execute { if (!running && holders.isNotEmpty()) startAll() }
        }

        /** Responder restarts after a network change (log / tests). */
        @Volatile var restarts = 0
            private set
    }
}
