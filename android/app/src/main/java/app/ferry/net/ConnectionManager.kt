package app.ferry.net

import app.ferry.core.HostPort
import app.ferry.core.device.DeviceKey
import app.ferry.core.discovery.DatagramTransport
import app.ferry.core.discovery.DiscoveryClient
import app.ferry.core.discovery.LocateResult
import app.ferry.core.discovery.PcLocator
import app.ferry.core.discovery.PcStore
import app.ferry.core.model.AppInfo
import app.ferry.core.model.PcInfo
import app.ferry.core.model.Peer
import app.ferry.core.net.FerryApi
import app.ferry.core.net.Reach
import app.ferry.core.net.UnreachableTimer
import app.ferry.core.update.AppUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/** What Home / the TV header show (plan §4.3, §4.12). */
sealed interface ConnectionState {
    object Looking : ConnectionState
    data class Connected(val api: FerryApi, val info: PcInfo) : ConnectionState {
        val name: String get() = info.name.ifBlank { api.base.toString() }
        /** 2.3: which PC this is, for everything that is remembered or started for it. */
        val key: DeviceKey get() = DeviceKey.of(info.id, info.name)
    }
    data class NotFound(val candidates: List<Peer>) : ConnectionState
    object NoWifi : ConnectionState
    data class OldPc(val base: HostPort) : ConnectionState
    /** 2.2 (M232): the PC at [base] answered but refuses this phone's network; [name] = the PC's last known name. */
    data class NotHome(val base: HostPort, val name: String) : ConnectionState
}

/** The update banner's source (plan §4.8, design §4.6): set after each successful locate. */
sealed interface UpdateState {
    object None : UpdateState
    data class Available(val info: AppInfo) : UpdateState
}

/**
 * Wraps `:core`'s [PcLocator] (design §3.5, plan §1.3): locates on activity start, on network change and when a
 * request failed ([reportFailure]); publishes [state]; after each successful locate asks the PC for its app
 * bundle and sets [update] [C3]. One locate at a time: callers that queued behind a locate get its result.
 */
class ConnectionManager(
    private val scope: CoroutineScope,
    private val network: NetworkBinder,
    private val store: PcStore,
    private val self: () -> Pair<String, String>,
    private val installedVersionCode: Long,
    private val update: MutableStateFlow<UpdateState>,
    private val log: (String) -> Unit,
    /** 2.1 events: every locate (`disc`, Detailed; `retry` = n for a quiet back-off retry, else 0) and each new result (`conn`) [L1]. */
    private val onLocate: (result: String, ms: Long, changed: Boolean, retry: Int) -> Unit = { _, _, _, _ -> },
    /** The TV keeps a fixed 10 s retry (mains power); the phone backs off (M19). */
    private val fixedRetry: () -> Boolean = { false },
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    /** A locate found the PC (its `/info` answered): clock offset, log shipping (CP137). */
    private val onConnected: (PcInfo) -> Unit = {},
    /** B19 (design §6.3): "PC not found" only after 10 s of failed locates in a row (debug `UNREACHABLE_S`). */
    val unreachable: UnreachableTimer = UnreachableTimer(clock),
    /** B19/B20: "not found" is shown now after [unreachableS] s; [name] = the PC tried (last known name). */
    private val onNotFound: (name: String, unreachableS: Long) -> Unit = { _, _ -> },
    /** The PC's name as last remembered (null: never found), for NotHome and the `not_found` line. */
    private val lastName: () -> String? = { null },
    /** 2.3 (CP322): the app's one maker of clients; the second value = the id of the device it is for (`X-Ferry-To`). */
    private val open: (HostPort, String?) -> FerryApi,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Looking)
    val state: StateFlow<ConnectionState> = _state
    private val lock = Mutex()
    /** Locates begun so far, and the number of the last one that finished (−1 = none). */
    @Volatile private var started = 0
    @Volatile private var lastFinished = -1

    /** M19: when the next quiet retry is due while a screen is visible and nothing was found. */
    private val retry by lazy { RetrySchedule(clock(), fixed = fixedRetry()) }

    /** Back to the fast first minute: screen resumed, "Try again", network change (M19). */
    fun resetRetry() = retry.reset(clock())

    init {
        scope.launch {
            network.chosen.map { it?.network }.distinctUntilChanged().drop(1).collect {
                // Only once the app has started locating (activity start), never from the process start alone.
                if (started > 0) {
                    resetRetry()
                    log("network changed → locate again")
                    relocate()
                }
            }
        }
    }

    /** Screenshot tour only (Ph10): shows [s] as if a locate had found it, until the next locate. */
    @androidx.annotation.VisibleForTesting
    fun showForTest(s: ConnectionState) {
        heldForTest = true
        _state.value = s
    }

    /** A state put up by [showForTest] stays until the next asked-for locate ([retryIfNotFound] leaves it alone). */
    @Volatile private var heldForTest = false

    /**
     * Audit O16 [P8]: called every [RETRY_TICK_MS] while a Ferry screen is visible; retries when the [RetrySchedule] says so (M19). If the PC was not found (or there
     * was no Wi-Fi), looks again **quietly**: the screen keeps saying "not found" (no flicker to "Looking…", an
     * address being typed is not disturbed) and changes only when the PC is there. So starting Ferry on the PC
     * after opening the app needs no "Try again".
     */
    suspend fun retryIfNotFound() {
        val s = _state.value
        // B19: while a failed locate is held as "Looking" (< 10 s unreachable), keep probing; once the window is over,
        // probe at once so "not found" shows without waiting for the next back-off step.
        val holding = s == ConnectionState.Looking && unreachable.failingSince != null
        if (heldForTest || (s !is ConnectionState.NotFound && s != ConnectionState.NoWifi && s !is ConnectionState.NotHome && !holding)) return
        val now = clock()
        if (holding && unreachable.windowOver()) {
            relocate(quiet = true, retryNo = retry.fired(now))
            return
        }
        if (!retry.due(now)) return
        relocate(quiet = true, retryNo = retry.fired(now))
    }

    /** The PC in use, or null. */
    fun api(): FerryApi? = (_state.value as? ConnectionState.Connected)?.api

    /** Activity start (`onStart`) and "Try again". */
    fun refresh() {
        heldForTest = false
        resetRetry()
        scope.launch { relocate() }
    }

    fun start() = refresh()

    /** A request to the PC failed with a network error: find it again in the background. */
    fun reportFailure() = refresh()

    /** Locates now (or waits for the locate in progress) and returns the PC's API, or null. */
    suspend fun relocate(quiet: Boolean = false, retryNo: Int = 0): FerryApi? {
        val asked = started // a locate that begins from now on answers this request
        return lock.withLock {
            // Ph4 CI (B41): only a locate that *began after* the request may answer it; one already running
            // when the request came may have used old settings (e.g. before a test or the user set the address).
            if (lastFinished >= asked) return@withLock api()
            val me = started++
            if (!quiet && _state.value !is ConnectionState.Connected) _state.value = ConnectionState.Looking
            val t0 = System.currentTimeMillis()
            val r = try {
                locator().locate()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("locate failed: $e")
                LocateResult.NotFound(emptyList())
            }
            val found = when (r) {
                // 2.3 (rule 0): from here on a client for exactly the PC that answered
                is LocateResult.Found -> ConnectionState.Connected(DeviceKey.of(r.info.id, r.info.name).id?.let { open(r.api.base, it) } ?: r.api, r.info)
                is LocateResult.OldPc -> ConnectionState.OldPc(r.base)
                is LocateResult.NotHome -> ConnectionState.NotHome(r.base, lastName() ?: r.base.host)
                is LocateResult.NotFound -> ConnectionState.NotFound(r.candidates)
                LocateResult.NoNetwork -> ConnectionState.NoWifi
            }
            // B19: a PC that answered (found, older, refusing this network) ends the streak; "not found" waits
            // until every locate of the last 10 s failed — until then the screen keeps "Looking for <PC>…".
            val reach = unreachable.probe(found !is ConnectionState.NotFound)
            val s = if (found is ConnectionState.NotFound && reach == Reach.Looking) ConnectionState.Looking else found
            if (found is ConnectionState.NotFound && reach == Reach.NotFound && _state.value !is ConnectionState.NotFound) {
                onNotFound(lastName() ?: "unknown", unreachable.unreachableS())
            }
            // A quiet retry that finds nothing again says so once, not every 10 s.
            val changed = !(quiet && s == _state.value)
            onLocate(
                when (s) {
                    is ConnectionState.Connected -> "connected"
                    is ConnectionState.NotFound -> "not_found"
                    is ConnectionState.OldPc -> "old_pc"
                    is ConnectionState.NotHome -> "not_home_network"
                    ConnectionState.NoWifi -> "no_wifi"
                    ConnectionState.Looking -> "looking" // B19: a held failure (< 10 s) is not "not found" yet
                },
                System.currentTimeMillis() - t0, changed, retryNo,
            )
            if (changed) log("locate: " + when (s) {
                is ConnectionState.Connected -> "connected to ${s.name} at ${s.api.base} (Ferry ${s.info.version})"
                is ConnectionState.NotFound -> "not found (${s.candidates.size} answered the broadcast)"
                is ConnectionState.OldPc -> "older Ferry at ${s.base}"
                is ConnectionState.NotHome -> "${s.base} answered but refuses this network (not_home_network)"
                ConnectionState.Looking -> "not found yet (${unreachable.unreachableS()} s); still looking"
                else -> s.javaClass.simpleName
            })
            _state.value = s
            lastFinished = me
            if (r is LocateResult.Found) {
                checkUpdate(r.api)
                onConnected(r.info)
            }
            (s as? ConnectionState.Connected)?.api
        }
    }

    /** Every PC that answers a broadcast now (Settings' list; PcLocator returns only the one it uses). */
    suspend fun discoverPcs(): List<Peer> = discoverAll().filter { it.deviceType == "pc" }

    /** TVs with Ferry open that answer a broadcast now (`device_type "tv"`, Play on TV, design §3.5) [P9]. */
    suspend fun discoverTvs(): List<Peer> = discoverAll().filter { it.deviceType == "tv" }

    /** 2.3: every Ferry device that answers a broadcast now, this one too if it answers discovery (`Devices` drops it). */
    suspend fun discoverAll(): List<Peer> {
        val d = discoveryClient() ?: return emptyList()
        return try {
            d.discover()
        } catch (e: IOException) {
            log("discover failed: $e")
            emptyList()
        }
    }

    companion object {
        /** How often the visible screen asks [retryIfNotFound]; the [RetrySchedule] decides whether a retry is due. */
        const val RETRY_TICK_MS = 1_000L
    }

    private fun checkUpdate(api: FerryApi) {
        scope.launch {
            val info = try {
                api.appInfo()
            } catch (e: IOException) {
                log("app info failed: $e")
                return@launch
            }
            val newer = AppUpdate.isNewer(info, installedVersionCode)
            update.value = if (newer && info != null) UpdateState.Available(info) else UpdateState.None
            if (newer) log("update available: ${info?.versionName} (${info?.versionCode} > $installedVersionCode)")
        }
    }

    private fun discoveryClient(): DiscoveryClient? {
        if (!network.hasNetwork) return null
        return DiscoveryClient(
            transport = { DatagramTransport(binder = network::bindDatagram) },
            targets = { network.broadcastTargets() },
            self = self(),
            log = log,
        )
    }

    private fun locator() = PcLocator(
        clientFor = { hp -> open(hp, null) },
        discovery = discoveryClient(),
        store = store,
        log = log,
    )
}
