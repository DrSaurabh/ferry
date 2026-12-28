package app.ferry

import app.ferry.core.cast.ReceivedFiles
import app.ferry.core.HostPort
import app.ferry.delete.DeleteFlow
import app.ferry.delete.DeleteOriginals
import app.ferry.delete.NoDeleting
import app.ferry.delete.PcCopies
import app.ferry.core.device.Device
import app.ferry.core.device.BoundApi
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.Devices
import app.ferry.core.fs.SendDest
import app.ferry.core.model.Peer
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryClient
import app.ferry.core.net.UnreachableTimer
import app.ferry.core.upload.UploadTarget
import android.app.Application
import android.os.Build
import android.util.Log
import app.ferry.cast.Casting
import app.ferry.core.SystemClock
import app.ferry.core.log.Detail
import app.ferry.core.log.EventLog
import app.ferry.core.log.LogReader
import app.ferry.core.log.LogStateStore
import app.ferry.log.DeviceNames
import app.ferry.log.LogShipper
import app.ferry.log.SendEvents
import app.ferry.data.Prefs
import app.ferry.data.BookStore
import app.ferry.data.ReceivedStore
import app.ferry.data.ResumeStore
import app.ferry.data.StaleFiles
import app.ferry.media.MediaRepo
import app.ferry.media.UploadItemFactory
import coil.ImageLoader
import app.ferry.net.ConnectionManager
import app.ferry.net.ConnectionState
import app.ferry.net.ConnectionState.Connected
import app.ferry.media.PreparedItem
import app.ferry.core.queue.SendQueue
import app.ferry.net.HomeNetworks
import app.ferry.net.NetworkBinder
import app.ferry.net.UpdateState
import app.ferry.service.Downloads
import app.ferry.send.RunItem
import app.ferry.send.SendRuns
import app.ferry.core.queue.QueueFiles
import app.ferry.core.upload.UploadItem
import app.ferry.queue.QueueWaits
import app.ferry.queue.SendQueues
import app.ferry.queue.ResumeScheduler
import app.ferry.queue.QueueKeeper
import app.ferry.queue.PendingCopier
import app.ferry.queue.AndroidCopyFs
import app.ferry.queue.QueueItems
import app.ferry.share.PhoneShareServer
import app.ferry.service.Notifications
import app.ferry.core.model.OutboxList
import app.ferry.install.ApkCheck
import app.ferry.install.AppUpdater
import app.ferry.media.DownloadSinks
import app.ferry.ui.reader.DocCache
import kotlinx.coroutines.CancellationException
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import java.io.File

/**
 * Manual DI (plan §1.3, design §3.4): the process-wide objects and state flows. Created once in
 * [FerryApp.onCreate]; every test class starts in a fresh process (the host force-stops the app, §4.14).
 */
object AppGraph {
    lateinit var app: Application
        private set
    lateinit var prefs: Prefs
        private set
    /** The 2.1 event log (design §7.1, CP108): every `log()`, `event()` and `detailed()` line goes here. */
    lateinit var events: EventLog
        private set

    /** 2.0 name kept for the androidTests that read `ringLog.snapshot()` [PS3]: the event log's in-memory tail. */
    val ringLog: EventLog get() = events

    /** Sends the event log to the PC (CP137). */
    lateinit var shipper: LogShipper
        private set

    /** This phone's/TV's name chain (M25-C15). */
    lateinit var names: DeviceNames
        private set
    lateinit var network: NetworkBinder
        private set

    /** S1 (Ph21b): the home networks Ferry's servers answer (TV receiver + discovery, phone cast file server). */
    lateinit var homeNetworks: HomeNetworks
        private set
    lateinit var connection: ConnectionManager
        private set

    /** 2.3: every Ferry device on the home network, and the way to exactly one of them (rule 0). */
    lateinit var devices: Devices
        private set

    /** Debug only (CP320): `app.ferry.debug.PEERS`, devices that no broadcast reaches (emulator). Only added, never trusted. */
    @Volatile var debugPeers: List<HostPort> = emptyList()

    /** The PC found last in this process and where, for a send while it isn't there. */
    @Volatile private var lastPc: Pair<DeviceKey, HostPort>? = null

    /**
     * 2.3 (rule 0): asked **only when Send is tapped**, never by a run. The PC a send goes to that is started now = the one the phone shows. Not there: the one chosen or found
     * last. A typed address that never answered has no name yet: then it is the first PC that answers, as in 2.2.
     */
    fun pcTarget(): UploadTarget {
        val c = connection.state.value as? ConnectionState.Connected
        val last = lastPc
        val typed = prefs.manual
        val chosen = DeviceKey(prefs.chosenId, prefs.chosenName ?: prefs.lastPcName ?: "")
        val key = when {
            c != null -> c.key
            last != null && (typed == null || typed == last.second) && (if (chosen.id != null) chosen.id == last.first.id
                else prefs.chosenName == null || chosen.fits(null, last.first.name)) -> last.first
            typed != null && chosen.id == null -> DeviceKey(null, "")
            else -> chosen
        }
        return UploadTarget.of(key, Device.PC)
    }

    private fun Connected.isFor(k: DeviceKey) = k.unknown || Devices.fits(k, info.id, info.name, info.deviceType)

    /** Where the device of a run is, if it happens to be the PC in use; the engine still asks who answers there. */
    private fun apiFor(k: DeviceKey): FerryApi? = (connection.state.value as? Connected)?.takeIf { it.isFor(k) }?.api

    /**
     * The device of a waiting send or download, and no other. If it may be the PC in use: 2.2's way first (that also updates what the screens
     * show). Else, or if another PC was found, by its key.
     */
    private suspend fun findAgain(k: DeviceKey, quiet: Boolean = false): FerryApi? {
        if ((connection.state.value as? Connected)?.isFor(k) != false) {
            val a = connection.relocate(quiet)
            if (a != null && (connection.state.value as? Connected)?.isFor(k) != false) return a
        }
        return if (k.unknown) null else devices.find(k)?.api
    }

    /** The device [k] where the PC in use is, if it proves there to be that device (its id, asked now); saves a search of seconds. */
    private suspend fun atHand(k: DeviceKey): BoundApi? =
        (connection.state.value as? Connected)?.takeIf { it.isFor(k) }?.let { devices.bind(k, it.api.base) }

    /** What the background check learns about the PC of one waiting queue; [name] = as it is called now. */
    class Look(val found: Boolean, val name: String, val noWifi: Boolean)

    suspend fun lookFor(q: SendQueue): Look {
        val key = QueueFiles.device(q)
        val found = findAgain(key, quiet = true) != null
        val now = (connection.state.value as? Connected)?.takeIf { found && it.isFor(key) }?.name
        return Look(found, now ?: key.name.ifBlank { app.getString(R.string.your_pc) }, !found && connection.state.value == ConnectionState.NoWifi)
    }

    /** Ferry is open: the waiting queues (file keys) whose own PC is there now. */
    suspend fun queuesToSend(): List<String> = sendQueues.read().filter { (_, q) ->
        val key = QueueFiles.device(q)
        q.sendable.isNotEmpty() && ((connection.state.value as? Connected)?.isFor(key) == true || !key.unknown && devices.find(key) != null)
    }.keys.toList()

    /** The upload queue (`AppGraph.transfer` of the plan is [SendRuns.state]); driven by TransferService (Ph5a). */
    lateinit var transfers: SendRuns

    /** Debug only (Ph15, plan §4.10): `app.ferry.debug.WAIT_LIMIT_MS` from MainActivity's intent; 0 = product 10 min. */
    @Volatile var debugWaitLimitMs = 0L

    /** Debug only (Ph18, plan §4.10): `app.ferry.debug.CAST_IDLE_MS`, the cast idle limit; 0 = product 10 min. */
    @Volatile var debugCastIdleMs = 0L

    /** Debug only (CP223, Ph23): the B19 "not found" window in ms (`app.ferry.debug.UNREACHABLE_S`); 0 = 10 s. */
    @Volatile var debugUnreachableMs = 0L

    /** The decoder caps of the TV last talked to (Ph18, U7 [PO12]: preview warning, "Play anyway"); null = unknown. */
    @Volatile var lastTvCaps: app.ferry.core.model.CapsInfo? = null

    /** Ph15 (M1, M5), 2.3: one `files/send-queue-<key>.json` per PC + `files/pending/` copies. */
    lateinit var sendQueues: SendQueues
        private set

    /** 2.3 Ph52 (rule 0): "Delete from this phone…" of a finished send. */
    lateinit var deletes: DeleteFlow
        private set

    /** Outbox downloads (Ph7), driven by TransferService (`ACTION_DOWNLOAD`). */
    lateinit var downloads: Downloads
        private set

    /** 2.3 (Ph47): other devices look at this phone and send to it while Ferry is open. */
    lateinit var share: PhoneShareServer
        private set

    /** 2.3 (Ph47): the list Received. */
    lateinit var received: ReceivedStore
        private set

    /** Phone → TV casting (Ph9): the session, driven by CastService. */
    lateinit var casting: Casting
        private set

    /** This process runs the TV's cast receiver (TV mode, or the debug loopback on a phone). */
    @Volatile var castReceiverOn = false

    /** The app update download (Ph7) [C3]. */
    lateinit var updater: AppUpdater
        private set

    /** The PC's outbox as last listed (From PC screen, Home badge). */
    val outbox = MutableStateFlow<OutboxList?>(null)

    /** Files left unsent when the previous process died mid-transfer [A8]; 0 = no banner. */
    val interrupted = MutableStateFlow(0)

    /** The send notification's "Feedback" was tapped: the Transfer screen shows the note dialog (L4, Ph14). */
    val wrongFromNotification = MutableStateFlow(false)

    /** Why the previous process ended (API 30+, `ExitReason`; null when unknown): the stop card rule (M23). */
    @Volatile var lastExit: String? = null
        private set

    /**
     * Startup cleanup (plan §4.2 [PB16]): Ferry's own unfinished `Download/Ferry` rows [B7], and files older than an
     * hour in `files/apk` (TV APKs [PB18]) and `files/update` ([StaleFiles], audit S5); downloads await it before
     * creating their first sink.
     */
    lateinit var cleanup: Deferred<Unit>
        private set

    val update = MutableStateFlow<UpdateState>(UpdateState.None)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** TV or phone layout; MainActivity may change it (debug override) before anything is shown. */
    @Volatile var isTv = false

    /** `files/logs/` (FileProvider `logs/` for "Share diagnostics log" [A14]): `ferry-app-log.txt` + `.1.txt`. */
    val logDir: File get() = File(app.filesDir, "logs")

    val logFile: File get() = events.file

    /** "Anna's phone": the user's name for it, the system's, else maker + model [B10, H76, M25-C15]. */
    val deviceName: String get() = names.name

    /** `clock peer=pc offset_ms=` (M18), written when the offset moved by more than a second. */
    @Volatile private var lastOffset: Long? = null

    fun pcTime(pcMs: Long) {
        val off = pcMs - System.currentTimeMillis()
        val last = lastOffset
        if (last == null || Math.abs(off - last) > 1_000) {
            lastOffset = off
            event("clock", "peer" to "pc", "offset_ms" to off)
        }
    }

    fun init(app: Application) {
        this.app = app
        prefs = Prefs(app)
        val dir = logDir
        events = EventLog(dir, SystemClock, LogStateStore(File(dir, EventLog.STATE_FILE_NAME)), {
            if (prefs.logDetailed) Detail.Detailed else Detail.Normal
        })
        isTv = DeviceMode.isTv(app, null)
        lastExit = ExitReason.last(app)
        event(
            "app.start", "ver" to BuildConfig.VERSION_NAME, "api" to Build.VERSION.SDK_INT,
            "tz" to EventLog.tzOffset(java.util.TimeZone.getDefault(), System.currentTimeMillis()),
            "exit" to (lastExit ?: "unknown"), "layout" to (if (isTv) "tv" else "phone"),
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
        )
        names = DeviceNames(app, { isTv }, { prefs.deviceNameOverride }, { prefs.installId }) { n, src ->
            event("device_name", "name" to n, "src" to src)
        }
        names.refresh()
        homeNetworks = HomeNetworks(app) { name, kv -> event(name, *kv) }
        network = NetworkBinder(app, { deviceName }, BuildConfig.VERSION_NAME, { prefs.installId }, { if (isTv) "tv" else "phone" }) {
            log("net", it)
        }
        val open = { at: HostPort, to: String? -> FerryClient(network.httpClient(), at, to = to) } // the only one (CP322)
        connection = ConnectionManager(
            scope = scope,
            network = network,
            store = prefs,
            self = { deviceName to (if (isTv) "tv" else "phone") },
            installedVersionCode = BuildConfig.VERSION_CODE.toLong(),
            update = update,
            log = { log("conn", it) },
            fixedRetry = { isTv },
            unreachable = UnreachableTimer({ android.os.SystemClock.elapsedRealtime() }),
            onNotFound = { name, s -> event("not_found", "kind" to "pc", "name" to name, "unreachable_s" to s) },
            lastName = { prefs.lastPcName ?: prefs.chosenName },
            onLocate = { result, ms, changed, retry ->
                // M8/M19: quiet back-off retries are logged only when something changed or as the first of a series.
                if (retry <= 1 || changed) detailed("disc", "target" to "pc", "result" to result, "ms" to ms, "retry" to retry)
                if (changed) event("conn", "peer" to "pc", "result" to result)
            },
            onConnected = { info ->
                if (info.name.isNotBlank() && prefs.lastPcName != info.name) prefs.lastPcName = info.name
                val pc = DeviceKey.of(info.id, info.name)
                SendDest.moved(prefs.sendDest, pc)?.let { prefs.sendDest = it } // 2.2 kept it by the PC's name (design §1.4)
                (connection.state.value as? Connected)?.let { lastPc = pc to it.api.base }
                info.timeMs?.let(::pcTime)
                shipper.afterPcCall()
            },
            open = open,
        )
        devices = Devices(
            discover = {
                // known addresses are asked, too: a network without broadcasts still has its PC (a Peer without name and type)
                connection.discoverAll() + (listOfNotNull(prefs.manual, prefs.lastKnown) + debugPeers).map { Peer("", "", it.host, it.port, "", 2) }
            },
            open = open,
            ownId = { prefs.deviceId },
            event = { name, kv -> event(name, *kv) },
        )
        sendQueues = SendQueues(app.filesDir, QueueWaits({ prefs.queueWaits }, { prefs.queueWaits = it }), { left ->
            if (left == 0) ResumeScheduler.cancel(app)
            Notifications.cancelQueued(app)
        }, { log("queue", it) })
        // A7 re-check R1: at process start no send runs yet: 2.2's queue becomes its PC's, leftover copies of earlier runs go.
        try {
            sendQueues.sweepOrphans() // first: a file that can't be read is put aside by the reading, its copies stay this time
            sendQueues.takeOver(app.getString(R.string.your_pc), if (prefs.checksStopped) 0 else prefs.waitingSince)
        } catch (e: Exception) {
            log("queue", "take-over and sweep: $e")
        }
        val items = UploadItemFactory(app, { 0L })
        val runItem = { p: PreparedItem ->
            RunItem(UploadItem(p.id, items.sourceFor(p), p.name, p.size, p.mtimeMs, p.original, skipPrecheck = p.unreadable, meta = p.meta, ref = p.ref, dest = p.dest), QueueItems.of(p))
        }
        transfers = SendRuns(
            api = { apiFor(it.key) },
            rediscover = { findAgain(it.key) },
            queues = sendQueues,
            newKeeper = { store, pc -> QueueKeeper(store, { PendingCopier(AndroidCopyFs(app), { log("queue", it) }) }, pc, System::currentTimeMillis, { log("queue", it) }) },
            prepare = runItem,
            load = { q, id -> QueueItems.toPrepared(q, app.filesDir, id).map(runItem) },
            log = { log("engine", it) },
            event = { name, kv -> event(name, *kv) },
            newSendEvents = { SendEvents(events, System::currentTimeMillis, onEnded = { shipper.afterSend() }) },
            onResume = { batch, left, src ->
                Notifications.cancelQueued(app)
                event("send.resume", "batch" to batch, "left" to left, "src" to src)
            },
            onQueued = { file ->
                sendQueues.waits.arm(file, System.currentTimeMillis())
                ResumeScheduler.schedule(app)
            },
        )
        deletes = DeleteFlow(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            phone = if (Build.VERSION.SDK_INT >= 30) DeleteOriginals(app) else NoDeleting,
            copies = { key -> PcCopies(key) { atHand(it) ?: devices.find(it) } }, // the PC of the send by its id, whichever is chosen now
            sdk = Build.VERSION.SDK_INT,
            event = { name, kv -> event(name, *kv) },
            waiting = { pc -> sendQueues.read().values.filter { it.pc.id != pc.id }.flatMap { q -> q.items.map { it.ref } } },
        )
        downloads = Downloads(
            api = ::apiFor,
            find = { findAgain(it) },
            sinkFor = { f -> (if (isTv) DownloadSinks.forApk(app) else DownloadSinks.forPhone(app))(f) }, // TV: APKs only [PB18]
            log = { log("download", it) },
            fsSinkFor = { f -> DownloadSinks.forPhoneFs(app)(f) }, // 2.2 Save to phone (phone only: the TV has no explorer saves)
        )
        received = ReceivedStore(File(app.filesDir, ReceivedStore.FILE)) { log("share", it) }
        share = PhoneShareServer(app)
        casting = Casting { log("cast", it) }
        updater = AppUpdater(scope, File(app.filesDir, "update"), { connection.api() }, { connection.relocate() },
            check = { ApkCheck.check(app, it) }) { log("update", it) }
        shipper = LogShipper(scope, events, LogReader(dir), { connection.api() }, SystemClock, ::pcTime, { log("logs", it) })
        interrupted.value = prefs.interruptedCount
        network.start()
        cleanup = scope.async(Dispatchers.IO) {
            DownloadSinks.cleanupLeftovers(app)
            // By age (audit S5): an APK handed to the installer just before this process start is left alone.
            val now = System.currentTimeMillis()
            StaleFiles.deleteOld(File(app.filesDir, "apk"), now) // TV APK downloads [PB18]
            StaleFiles.deleteOld(File(app.filesDir, "update"), now) // an older update APK
            // B7 (CO206, CS210): copies and books that a killed Ferry or a power cut left half done.
            val parts = StaleFiles.deleteParts(ReceivedFiles.dir(app.filesDir), ".copy-", now) +
                StaleFiles.deleteParts(File(app.cacheDir, "books"), "download-", now) +
                StaleFiles.deleteParts(docs.dir, DocCache.PART, now)
            if (parts > 0) log("cleanup", "deleted $parts unfinished download(s)")
            Unit
        }
    }

    /** TV video positions (Ph8b, design §5.2). */
    val resume: ResumeStore by lazy { ResumeStore(app) }
    /** 2.3 (Ph57, design §9): the documents this phone has looked at last. */
    val docs: DocCache by lazy { DocCache(File(app.cacheDir, "reading")) { log("reader", it) } }
    /** Reading places (Ph30: EPUB on the TV; 2.3: all documents, the phone's too). */
    val books: BookStore by lazy { BookStore(app) }

    /** Picker thumbnails (Coil + MediaStore thumbnails, plan §4.7); created on first use. */
    val thumbnails: ImageLoader by lazy { MediaRepo.thumbnailLoader(app) }

    fun httpClient(): OkHttpClient = network.httpClient()

    /** Lists the PC's outbox into [outbox]; false if there is no PC or the request failed. */
    suspend fun refreshOutbox(): Boolean {
        val c = connection.state.value as? Connected ?: return false
        return try {
            outbox.value = c.api.outbox().copy(from = c.key)
            shipper.afterPcCall()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            log("outbox", "list failed: $e")
            connection.reportFailure()
            false
        }
    }

    /** The 2.0 shim (CP108): `diag tag=<tag> msg="…"`, shown in the tail as `diag <tag> <msg>` (B107). */
    fun log(tag: String, msg: String) {
        Log.i("Ferry", "$tag: $msg")
        if (this::events.isInitialized) events.event("diag", "tag" to tag, "msg" to msg)
    }

    /** A 2.1 event (catalogue `docs/v2.1-log-events.md` part 1; `EventCatalogueTest`). */
    fun event(name: String, vararg kv: Pair<String, Any?>) {
        if (this::events.isInitialized) events.event(name, *kv)
    }

    /** A Detailed-only event (dropped when "Trial logging" is off, L2). */
    fun detailed(name: String, vararg kv: Pair<String, Any?>) {
        if (this::events.isInitialized) events.detailed(name, *kv)
    }
}
