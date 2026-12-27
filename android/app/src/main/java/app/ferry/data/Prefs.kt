package app.ferry.data

import android.content.Context
import app.ferry.core.HostPort
import app.ferry.core.device.DeviceId
import app.ferry.core.device.DeviceKey
import app.ferry.core.discovery.PcStore

/**
 * Small settings in SharedPreferences (plan §1.3, design §3.5, §4.2). Implements `:core`'s [PcStore] for the
 * `PcLocator`. Addresses are stored as "host:port" so the port survives even when it is the default.
 */
class Prefs(ctx: Context) : PcStore {
    private val sp = ctx.getSharedPreferences("ferry", Context.MODE_PRIVATE)

    override var lastKnown: HostPort?
        get() = host(K_LAST)
        set(v) = putHost(K_LAST, v)

    override var manual: HostPort?
        get() = host(K_MANUAL)
        set(v) {
            // 2.3 (design §1.4): another address typed = another choice, whoever answers there
            if (v != null && v != manual) sp.edit().remove(K_CHOSEN).remove(K_CHOSEN_ID).apply()
            putHost(K_MANUAL, v)
        }

    override var chosenName: String?
        get() = sp.getString(K_CHOSEN, null)
        set(v) = sp.edit().putString(K_CHOSEN, v).apply()

    /** 2.3 (design §1.4): the id of that PC; without a name: of the PC used last (`PcLocator` keeps both). */
    override var chosenId: String?
        get() = sp.getString(K_CHOSEN_ID, null)?.takeIf(DeviceId::ok)
        set(v) = sp.edit().putString(K_CHOSEN_ID, v).apply()

    /** The person picked [pc] at [at]: from now on this one is looked for; a typed address is dropped. */
    fun choosePc(pc: DeviceKey, at: HostPort) =
        sp.edit().putString(K_CHOSEN, pc.name).putString(K_CHOSEN_ID, pc.id).putString(K_LAST, "${at.host}:${at.port}").remove(K_MANUAL).apply()

    override val lastName: String? get() = lastPcName

    /** 2.2 (Ph23, B19/M232): the name of the PC found last, for "Looking for <PC>…" and the `not_found` line. */
    var lastPcName: String?
        get() = sp.getString(K_LAST_PC_NAME, null)
        set(v) = sp.edit().putString(K_LAST_PC_NAME, v).apply()

    /** 2.2 PC explorer (Ph27a, design §4.1): the sort chip ("name" | "date"), remembered. */
    var fsSort: String
        get() = sp.getString(K_FS_SORT, "name") ?: "name"
        set(v) = sp.edit().putString(K_FS_SORT, v).apply()

    /** 2.2 PC explorer (X1 "remembers the last folder"): the last opened folder as JSON `FsLoc`; null = none. */
    var fsLastFolder: String?
        get() = sp.getString(K_FS_LAST, null)
        set(v) = sp.edit().putString(K_FS_LAST, v).apply()

    /** 2.3: whose folder [fsLastFolder] is, JSON `DeviceKey`; null = kept by 2.2, of the PC there. */
    var fsLastDevice: String?
        get() = sp.getString(K_FS_LAST_DEVICE, null)
        set(v) = sp.edit().putString(K_FS_LAST_DEVICE, v).apply()

    /** 2.2 Send tab (X3, Ph27b): last destination per PC, JSON map by its id, in 2.2 by its name (`SendDest`); null = inbox everywhere. */
    var sendDest: String?
        get() = sp.getString(K_SEND_DEST, null)
        set(v) = sp.edit().putString(K_SEND_DEST, v).apply()

    /** 2.2 Settings (M3): "Each phone gets its own folder" (only for the Ferry inbox); default off. */
    var perPhoneFolder: Boolean
        get() = sp.getBoolean(K_PER_PHONE, false)
        set(v) = sp.edit().putBoolean(K_PER_PHONE, v).apply()

    /** 2.2 controller (M230): "More controls" open (true) or closed (default), remembered. */
    var ctlMoreOpen: Boolean
        get() = sp.getBoolean(K_CTL_MORE, false)
        set(v) = sp.edit().putBoolean(K_CTL_MORE, v).apply()

    /** 2.2 TV Settings (M243): "Let my phone open Ferry on this TV"; default on (off = no standby listener). */
    var tvStandby: Boolean
        get() = sp.getBoolean(K_TV_STANDBY, true)
        set(v) = sp.edit().putBoolean(K_TV_STANDBY, v).apply()

    /** 2.3 Ph56: "OK: text size and chapters" is shown only the first time a document is open. */
    var readerHintSeen: Boolean
        get() = sp.getBoolean("reader_hint_seen", false)
        set(v) = sp.edit().putBoolean("reader_hint_seen", v).apply()

    /** 2.2 (M243): Ferry has been opened on this TV at least once (the boot receiver starts the listener only then). */
    var tvOpenedOnce: Boolean
        get() = sp.getBoolean(K_TV_OPENED, false)
        set(v) = sp.edit().putBoolean(K_TV_OPENED, v).apply()

    /** 2.2 phone (design §5.4): TVs (install id or address) that answered `front` = blocked; the long message is shown once each. */
    var frontBlockedTvs: Set<String>
        get() = sp.getStringSet(K_FRONT_BLOCKED, emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet(K_FRONT_BLOCKED, v).apply()

    /** The TV used last for Play on TV [A24] (Ph9). */
    var lastTv: HostPort?
        get() = host(K_LAST_TV)
        set(v) = putHost(K_LAST_TV, v)

    /** That TV's name (shown before it has answered again). */
    var lastTvName: String?
        get() = sp.getString(K_LAST_TV_NAME, null)
        set(v) = sp.edit().putString(K_LAST_TV_NAME, v).apply()

    /** 2.3: its id, if it has told one. */
    val lastTvId: String?
        get() = sp.getString(K_LAST_TV_ID, null)?.takeIf(DeviceId::ok)

    /** The TV used last. [id] null = not known here; it stays if it is still the same TV at the same address. */
    fun rememberTv(at: HostPort, name: String, id: String?) {
        val keep = id ?: lastTvId.takeIf { at == lastTv && name == lastTvName }
        sp.edit().putString(K_LAST_TV, "${at.host}:${at.port}").putString(K_LAST_TV_NAME, name).putString(K_LAST_TV_ID, keep).apply()
    }

    var slideshowSeconds: Int
        get() = sp.getInt(K_SLIDESHOW, 5)
        set(v) = sp.edit().putInt(K_SLIDESHOW, v).apply()

    var welcomeDone: Boolean
        get() = sp.getBoolean(K_WELCOME, false)
        set(v) = sp.edit().putBoolean(K_WELCOME, v).apply()

    /** The setup step shown last (`SetupStep.logName`): setup left with Back on step 1 resumes there (H94, Ph13). */
    var firstSetupStep: String?
        get() = sp.getString(K_SETUP_STEP, null)
        set(v) = sp.edit().putString(K_SETUP_STEP, v).apply()

    /** Files still unsent when the process died (interrupted-transfer banner [A8], Ph5a). */
    var interruptedCount: Int
        get() = sp.getInt(K_INTERRUPTED, 0)
        set(v) = sp.edit().putInt(K_INTERRUPTED, v).apply()

    /** POST_NOTIFICATIONS asked once, when the first transfer starts [H23]. */
    var notificationsAsked: Boolean
        get() = sp.getBoolean(K_NOTIF, false)
        set(v) = sp.edit().putBoolean(K_NOTIF, v).apply()

    /** The media permission request was refused once; a second refusal leads to Settings (design §4.2). */
    var mediaDenied: Boolean
        get() = sp.getBoolean(K_MEDIA_DENIED, false)
        set(v) = sp.edit().putBoolean(K_MEDIA_DENIED, v).apply()

    /** 2.3 (design §3.4): the question about Downloads has been shown (in the setup, or once after an update). */
    var downloadsStepSeen: Boolean
        get() = sp.getBoolean(K_DOWNLOADS_SEEN, false)
        set(v) = sp.edit().putBoolean(K_DOWNLOADS_SEEN, v).apply()

    /** 2.3 (Ph58): the card of the guide that is open next time; null = the first. */
    var guideCard: String?
        get() = sp.getString(K_GUIDE_CARD, null)
        set(v) = sp.edit().putString(K_GUIDE_CARD, v).apply()

    /** "Trial logging" (L2, H55): Detailed while on (the 2.1 default), Normal when the user turns it off. */
    var logDetailed: Boolean
        get() = sp.getBoolean(K_LOG_DETAILED, true)
        set(v) = sp.edit().putBoolean(K_LOG_DETAILED, v).apply()

    /**
     * 4 hex chars, made at first use (CP126): `X-Ferry-Device-Id`, the PC's log folder and the TV name fallback.
     * Kept by [clear] (it names this install, it is not a setting).
     */
    val installId: String
        get() = sp.getString(K_INSTALL_ID, null) ?: synchronized(this) {
            sp.getString(K_INSTALL_ID, null) ?: newInstallId().also { sp.edit().putString(K_INSTALL_ID, it).commit() }
        }

    /**
     * 2.3 (design §1.1): this device's id for other Ferry devices, 16 hex, random, made once, never shown. Not the
     * [installId] of the log folders. Kept by [clear]: with a new one it would be another device.
     */
    val deviceId: String
        get() = sp.getString(K_DEVICE_ID, null)?.takeIf(DeviceId::ok) ?: synchronized(this) {
            sp.getString(K_DEVICE_ID, null)?.takeIf(DeviceId::ok) ?: DeviceId.new().also { sp.edit().putString(K_DEVICE_ID, it).commit() }
        }

    /** The user's own name for this phone (Settings, H76) or, 2.3, this TV (TV Menu); null/blank = the system name. */
    var deviceNameOverride: String?
        get() = sp.getString(K_DEVICE_NAME, null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString(K_DEVICE_NAME, v?.trim()?.takeIf { it.isNotEmpty() }).apply()

    /** Ph15 (M5, C12): when the current send queue started waiting in the background (0 = none). */
    var waitingSince: Long
        get() = sp.getLong(K_WAITING_SINCE, 0L)
        set(v) = sp.edit().putLong(K_WAITING_SINCE, v).apply()

    /** Ph15 (C12, D2): the periodic checks stopped after 3 days; opening Ferry re-arms them. */
    var checksStopped: Boolean
        get() = sp.getBoolean(K_CHECKS_STOPPED, false)
        set(v) = sp.edit().putBoolean(K_CHECKS_STOPPED, v).apply()

    /** 2.3 (rule 0): the same per queue file (`QueueWaits`); the two above are only read once more, when 2.2's queue is taken over. */
    var queueWaits: String?
        get() = sp.getString(K_QUEUE_WAITS, null)
        set(v) = sp.edit().putString(K_QUEUE_WAITS, v).apply()

    /** Tests start from a clean state (plan §4.14: never `pm clear`, which would drop granted permissions). */
    fun clear() {
        val id = sp.getString(K_INSTALL_ID, null)
        val device = sp.getString(K_DEVICE_ID, null)
        sp.edit().clear().apply {
            if (id != null) putString(K_INSTALL_ID, id)
            if (device != null) putString(K_DEVICE_ID, device)
        }.commit()
    }

    private fun host(key: String): HostPort? = sp.getString(key, null)?.let { HostPort.parse(it) }

    private fun putHost(key: String, v: HostPort?) {
        sp.edit().putString(key, v?.let { "${it.host}:${it.port}" }).apply()
    }

    private companion object {
        const val K_LAST = "last_pc"
        const val K_MANUAL = "manual_pc"
        const val K_CHOSEN = "chosen_pc_name"
        const val K_CHOSEN_ID = "chosen_pc_id" // 2.3 (Ph49b)
        const val K_LAST_TV_ID = "last_tv_id" // 2.3 (Ph49b)
        const val K_FS_LAST_DEVICE = "fs_last_device" // 2.3 (Ph49b)
        const val K_LAST_TV = "last_tv"
        const val K_LAST_TV_NAME = "last_tv_name"
        const val K_SLIDESHOW = "slideshow_seconds"
        const val K_WELCOME = "welcome_done"
        const val K_SETUP_STEP = "first_setup_step"
        const val K_INTERRUPTED = "interrupted_count"
        const val K_NOTIF = "notifications_asked"
        const val K_MEDIA_DENIED = "media_denied"
        const val K_DOWNLOADS_SEEN = "downloads_step_seen" // 2.3 (Ph48), default false
        const val K_GUIDE_CARD = "guide_card" // 2.3 (Ph58), default null
        const val K_LOG_DETAILED = "log_detailed"
        const val K_INSTALL_ID = "install_id"
        const val K_DEVICE_ID = "device_id" // 2.3 (Ph45)
        const val K_DEVICE_NAME = "device_name_override"
        const val K_WAITING_SINCE = "waiting_since"
        const val K_CHECKS_STOPPED = "checks_stopped"
        const val K_QUEUE_WAITS = "queue_waits"
        const val K_LAST_PC_NAME = "last_pc_name" // 2.2 (Ph23), default null
        const val K_FS_SORT = "fs_sort" // 2.2 (Ph27a), default "name"
        const val K_FS_LAST = "fs_last_folder" // 2.2 (Ph27a), default null
        const val K_SEND_DEST = "send_dest" // 2.2 (Ph27b), default null = inbox
        const val K_PER_PHONE = "per_phone_folder" // 2.2 (Ph27b, M3), default false
        const val K_CTL_MORE = "ctl_more_open" // 2.2 (Ph29b, M230), default false
        const val K_TV_STANDBY = "tv_standby" // 2.2 (Ph29c, M243), default true
        const val K_TV_OPENED = "tv_opened_once" // 2.2 (Ph29c, M243)
        const val K_FRONT_BLOCKED = "front_blocked_tvs" // 2.2 (Ph29c, design §5.4)

        fun newInstallId(): String = String.format(java.util.Locale.US, "%04x", java.security.SecureRandom().nextInt(0x10000))
    }
}
