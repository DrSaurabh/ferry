package app.ferry.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Phone → TV casting (design §5.5, §6).

/**
 * One file the TV fetches from the phone's `CastFileServer`. [takenMs] (2.2, CO10): the phone's `DATE_TAKEN` for the
 * TV's date line (left out when unknown; older TVs ignore it). [mtimeMs] (2.2, Ph35): a PC file's date, sent with
 * `open` so the TV builds the same resume key as for its own Browse PC (B14); older TVs ignore it.
 */
@Serializable
data class CastItem(
    val url: String,
    val name: String,
    val mime: String,
    val size: Long = -1,
    @SerialName("taken_ms") val takenMs: Long? = null,
    @SerialName("mtime_ms") val mtimeMs: Long? = null,
)

/**
 * `POST /api/v1/cast` body. [kind] = [VIDEO] | [PHOTOS] | [DOCUMENT] (2.1, one PDF/txt item, design §1.2);
 * [start] = index of the first item to show. [source] (2.1) defaults to "phone" when absent (2.0 phones omit it).
 */
@Serializable
data class CastRequest(
    val kind: String,
    val from: String = "",
    @SerialName("interval_ms") val intervalMs: Long = 5_000,
    val start: Int = 0,
    val items: List<CastItem>,
    val source: String? = null,
) {
    companion object {
        const val VIDEO = "video"
        const val PHOTOS = "photos"
        const val DOCUMENT = "document"

        /** Ph32 (M2): one file the TV keeps in `files/received/` ([app.ferry.core.cast.ReceivedFiles]). Sent only
         *  to a TV whose state `accepts` "copy" ([app.ferry.core.cast.TvFeatures]); older TVs answer 400. */
        const val COPY = "copy"
    }
}

/**
 * `POST /api/v1/control` body (2.0 actions + TV control API v2, design §1.1, plan §2.4 [CP127]). Every field but
 * [action] is optional, so 2.0 bodies (`{"action":"seek","delta_ms":-10000}`) still decode; [id] = the phone's log
 * `seq` (TV logs it in `ctl.rx`). Which fields each action needs: [ControlValidation].
 */
@Serializable
data class ControlRequest(
    val action: String,
    @SerialName("delta_ms") val deltaMs: Long? = null,
    @SerialName("interval_ms") val intervalMs: Long? = null,
    val id: Long? = null,
    val key: String? = null,
    @SerialName("position_ms") val positionMs: Long? = null,
    val zoom: String? = null,
    @SerialName("pan_dx") val panDx: Double? = null,
    @SerialName("pan_dy") val panDy: Double? = null,
    val volume: String? = null,
    val text: String? = null,
    val submit: Boolean? = null,
    val on: Boolean? = null,
    val kind: String? = null,
    val items: List<CastItem>? = null,
    val start: Int? = null,
    val source: String? = null,
    // TV control API v3 (2.2, design §5.3; plan §2.3). Which action needs which: `ControlV3` (app.ferry.core.cast).
    /** `zoom` (absolute scale, 1–4; books 0.8–2.0) or `volume` (absolute step, whole number 0..max). */
    val level: Double? = null,
    /** `scrub`: start | move | end (with [positionMs]). */
    val phase: String? = null,
    /** `frame`: −1 or 1. */
    val dir: Int? = null,
    /** `speed`: 0.5 | 0.75 | 1 | 1.25 | 1.5 | 2. */
    val value: Double? = null,
    /** `loop`: set_a | set_b | clear (or [aMs] + [bMs]). */
    val op: String? = null,
    @SerialName("a_ms") val aMs: Long? = null,
    @SerialName("b_ms") val bMs: Long? = null,
) {
    companion object {
        const val TOGGLE = "toggle"
        const val PLAY = "play"
        const val PAUSE = "pause"
        const val NEXT = "next"
        const val PREV = "prev"
        const val SEEK = "seek"
        const val STOP = "stop"
        const val INTERVAL = "interval"
        /** The 2.0 actions (a 2.0 TV answers 400 to anything else). */
        val ACTIONS = setOf(TOGGLE, PLAY, PAUSE, NEXT, PREV, SEEK, STOP, INTERVAL)

        // TV control API v2 (2.1)
        const val KEY = "key"
        const val SEEK_TO = "seek_to"
        const val ZOOM = "zoom"
        const val VOLUME = "volume"
        const val TEXT = "text"
        const val SHUFFLE = "shuffle"
        const val DATE_LINE = "date_line"
        const val OPEN = "open"
        val ACTIONS_V2 = setOf(KEY, SEEK_TO, ZOOM, VOLUME, TEXT, SHUFFLE, DATE_LINE, OPEN)
        val ALL_ACTIONS = ACTIONS + ACTIONS_V2

        /** `key` values (M6: back and home are not injected as keys; see the TV's `TvRemoteBridge`). */
        val KEYS = setOf("up", "down", "left", "right", "ok", "back", "home", "menu", "rewind", "ff")
        val ZOOMS = setOf("in", "out", "fit")
        val VOLUMES = setOf("up", "down", "mute", "unmute")
        val OPEN_KINDS = setOf(CastRequest.VIDEO, CastRequest.PHOTOS, CastRequest.DOCUMENT)
        /** S5 (design §7.5): the TV accepts `text` up to 1 000 chars (2.1: 200). */
        const val MAX_TEXT = 1000

        /** What the phone's typing box sends at most: 200, so a 2.1 TV (limit 200) still takes it (mixed versions). */
        const val MAX_TEXT_SEND = 200
    }
}

/**
 * The TV's answer to a valid control request (plan §2.4): applied (200 `{"ok":true,"result":"applied"}`) or
 * ignored with a reason (409 `{"result":"ignored","why":"…"}`).
 */
data class ControlResult(val applied: Boolean, val why: String? = null) {
    /** For the `ctl.rx result=` field: `applied` or `ignored:<why>`. */
    val logText: String get() = if (applied) "applied" else "ignored:$why"

    companion object {
        val APPLIED = ControlResult(true)
        fun ignored(why: String) = ControlResult(false, why)

        const val NO_PLAYER = "no_player"
        const val NOT_ZOOMABLE = "not_zoomable"
        const val NO_TEXT_FIELD = "no_text_field"
        const val VOLUME_FIXED = "volume_fixed"
        const val NOT_FOREGROUND = "not_foreground"
    }
}

/** Which fields each control action needs (design §1.1); pure, shared by the TV server and its tests. */
object ControlValidation {
    /** null = valid; else the reason for the 400. */
    fun problem(c: ControlRequest): String? = when (c.action) {
        ControlRequest.SEEK -> if (c.deltaMs == null) "seek needs delta_ms" else null
        ControlRequest.INTERVAL -> if (c.intervalMs == null || c.intervalMs <= 0) "interval needs interval_ms > 0" else null
        in ControlRequest.ACTIONS -> null
        ControlRequest.KEY -> if (c.key == null || c.key !in ControlRequest.KEYS) "unknown key" else null
        ControlRequest.SEEK_TO -> if (c.positionMs == null || c.positionMs < 0) "seek_to needs position_ms >= 0" else null
        ControlRequest.ZOOM -> zoomProblem(c)
        ControlRequest.VOLUME -> if (c.volume == null || c.volume !in ControlRequest.VOLUMES) "unknown volume" else null
        ControlRequest.TEXT -> if (c.text == null || c.text.length > ControlRequest.MAX_TEXT) "text needs text (<= 1000 chars)" else null
        ControlRequest.SHUFFLE, ControlRequest.DATE_LINE -> if (c.on == null) "${c.action} needs on" else null
        ControlRequest.OPEN -> openProblem(c)
        else -> "unknown action"
    }

    private fun zoomProblem(c: ControlRequest): String? {
        val pan = c.panDx != null || c.panDy != null
        if (c.zoom == null && !pan) return "zoom needs zoom or pan_dx/pan_dy"
        if (c.zoom != null && c.zoom !in ControlRequest.ZOOMS) return "unknown zoom"
        val inRange = listOfNotNull(c.panDx, c.panDy).all { it in -1.0..1.0 }
        return if (inRange) null else "pan out of -1..1"
    }

    private fun openProblem(c: ControlRequest): String? {
        val items = c.items
        if (c.kind == null || c.kind !in ControlRequest.OPEN_KINDS) return "open needs kind video|photos|document"
        if (items.isNullOrEmpty()) return "open needs items"
        if ((c.start ?: 0) !in items.indices) return "start out of range"
        if (!items.all { it.url.startsWith("http://") && it.name.isNotEmpty() }) return "bad item"
        return null
    }
}

/** `GET /api/v1/state` reply. [kind] = video | photos | idle. */
@Serializable
data class CastState(
    val kind: String = IDLE,
    val index: Int = 0,
    val count: Int = 0,
    val title: String? = null,
    val playing: Boolean = false,
    @SerialName("position_ms") val positionMs: Long = 0,
    @SerialName("duration_ms") val durationMs: Long = 0,
    @SerialName("interval_ms") val intervalMs: Long = 0,
) {
    companion object {
        const val IDLE = "idle"
    }
}

/**
 * TV state v2, `GET /api/v1/state` (design §1.3, plan §2.5): a superset of 2.0's [CastState] (same names for the
 * 2.0 fields), so a 2.0 phone keeps reading a 2.1 TV and a 2.1 phone reads a 2.0 TV: every field has a default and
 * a missing [api] means **1** (a 2.0 TV, M16). Null fields are left out of the JSON (`FerryJson`, B163): a missing
 * `volume` = fixed volume (M13), a missing `text_field` / `page` = none.
 */
@Serializable
data class TvStateV2(
    val api: Int = 1,
    val app: String? = null,
    val device: String? = null,
    val screen: String = SCREEN_OTHER,
    val kind: String = CastState.IDLE,
    val source: String = SOURCE_NONE,
    val title: String? = null,
    val index: Int = 0,
    val count: Int = 0,
    val playing: Boolean = false,
    @SerialName("position_ms") val positionMs: Long = 0,
    @SerialName("duration_ms") val durationMs: Long = 0,
    @SerialName("interval_ms") val intervalMs: Long = 0,
    val shuffle: Boolean = false,
    @SerialName("date_line") val dateLine: Boolean = false,
    val zoom: ZoomInfo = ZoomInfo(),
    val volume: VolumeInfo? = null,
    @SerialName("text_field") val textField: TextFieldInfo? = null,
    val caps: CapsInfo = CapsInfo(),
    val page: PageInfo? = null,
    @SerialName("time_ms") val timeMs: Long = 0,
    /** 2.2 (CO10): false = no photo on show has a date (the phone hides its Date switch); null = an older TV. */
    @SerialName("date_available") val dateAvailable: Boolean? = null,
    // State v3 (2.2, design §5.3; plan §2.3 `TvStateV3`): all optional, so null = an older TV (or not filled yet) and
    // the JSON a v2 TV writes is unchanged (`explicitNulls = false`). See `TvStateV3` in app.ferry.core.cast.
    /** M201: false = Ferry is not in front on the TV (only state, info and `front` are answered). */
    val foreground: Boolean? = null,
    /** Name of the overlay on the TV (e.g. "menu"), null = none. */
    val overlay: String? = null,
    /** Playback speed (R23), 1.0 = normal. */
    val speed: Double? = null,
    /** A–B loop (R24), null = none. */
    val loop: LoopInfo? = null,
    /** Frame interval the TV steps by (R22, M210). */
    @SerialName("frame_ms") val frameMs: Long? = null,
    /** Explorer path for the phone's status line (design §4.4: "C: › Videos"). */
    val path: String? = null,
    /** EPUB book (T21, Ph30). */
    val book: BookInfo? = null,
    /** Playlist position (B17). */
    val playlist: PlaylistInfo? = null,
    /**
     * Ph32 (M2, B388): what else this TV takes from a phone — [TvFeatures.COPY] (`kind:"copy"`) and
     * [TvFeatures.INSTALL] (`{"action":"install"}`). null = an older TV (2.1, or a 2.2 build before Ph32).
     */
    val accepts: List<String>? = null,
    /** Ph32 (M2, B388): the copy / Ferry update the TV is receiving from a phone (or the last one), null = none. */
    val copy: CopyInfo? = null,
) {
    /** The 2.0 view of this state (what a 2.0 phone reads). */
    fun toCastState() = CastState(kind, index, count, title, playing, positionMs, durationMs, intervalMs)

    companion object {
        const val API = 2
        const val SCREEN_HOME = "home"
        const val SCREEN_PLAYER = "player"
        const val SCREEN_VIEWER = "viewer"
        const val SCREEN_DOC = "doc"
        const val SCREEN_CAST_VIDEO = "cast_video"
        const val SCREEN_CAST_PHOTOS = "cast_photos"
        const val SCREEN_CAST_DOC = "cast_doc"
        const val SCREEN_PC_NOT_FOUND = "pc_not_found"
        /** Ph28a (design §4.4): the TV explorer (its `path` comes with state v3, Ph29a). */
        const val SCREEN_EXPLORER = "explorer"
        const val SCREEN_OTHER = "other"
        const val SOURCE_PC = "pc"
        const val SOURCE_PHONE = "phone"
        const val SOURCE_NONE = "none"

        /** The 2.0 fields of [s] in a v2 state (TV, while a cast from the phone is on screen). */
        fun fromCast(s: CastState, screen: String, source: String = SOURCE_PHONE) = TvStateV2(
            screen = screen, kind = s.kind, source = source, title = s.title, index = s.index, count = s.count,
            playing = s.playing, positionMs = s.positionMs, durationMs = s.durationMs, intervalMs = s.intervalMs,
        )
    }
}

/** [min], [max], [kind] (`view` | `text`): state v3 (2.2); null on older TVs (the phone then uses 1–4, `view`). */
@Serializable
data class ZoomInfo(
    val zoomable: Boolean = false,
    val level: Double = 1.0,
    val min: Double? = null,
    val max: Double? = null,
    val kind: String? = null,
)

/** State v3 `loop` (R24). */
@Serializable
data class LoopInfo(@SerialName("a_ms") val aMs: Long, @SerialName("b_ms") val bMs: Long)

/** State v3 `book` (T21): [percent] 0–100. */
@Serializable
data class BookInfo(val title: String, val percent: Int)

/** State v3 `playlist` (B17). */
@Serializable
data class PlaylistInfo(val index: Int, val count: Int)

@Serializable
data class VolumeInfo(val level: Int = 0, val max: Int = 0, val muted: Boolean = false)

@Serializable
data class TextFieldInfo(val label: String, val value: String)

/** Largest size per codec the TV's **hardware** decoders take ("1920x1080"), null = none (M7). */
@Serializable
data class CapsInfo(
    @SerialName("avc_max") val avcMax: String? = null,
    @SerialName("hevc_max") val hevcMax: String? = null,
    val hevc10: Boolean = false,
    @SerialName("vp9_max") val vp9Max: String? = null,
)

@Serializable
data class PageInfo(val n: Int, val of: Int)

/**
 * Ph32 (M2, B388): a file the TV gets from a phone. [kind] = `copy` (kept in `files/received/`) | `install` (Ferry's
 * own update); [state] = running | ok (kept) | failed ([why]) | not_ferry (an APK that isn't a Ferry update, deleted)
 * | installer (handed to the system installer: the TV remote must confirm, M242). [got]/[size] in bytes ([size] −1 =
 * unknown). [id] counts the TV's copies, so the phone knows the answer belongs to its own request.
 */
@Serializable
data class CopyInfo(
    val id: Int,
    val kind: String,
    val name: String,
    val state: String,
    val got: Long = 0,
    val size: Long = -1,
    val why: String? = null,
    val from: String? = null,
) {
    val done: Boolean get() = state != RUNNING

    companion object {
        const val COPY = "copy"
        const val INSTALL = "install"
        const val RUNNING = "running"
        const val OK = "ok"
        const val FAILED = "failed"
        const val NOT_FERRY = "not_ferry"
        const val INSTALLER = "installer"
    }
}
