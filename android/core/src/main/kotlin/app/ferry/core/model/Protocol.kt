package app.ferry.core.model

import app.ferry.core.fs.FsLoc
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Wire models of the PC protocol (design §2.3). Field names follow ferry.py's JSON exactly.

/** `GET /api/v1/info`. v1 PCs send no `protocol`: it then reads as 1 (→ OldPc [B15]). */
@Serializable
data class PcInfo(
    val app: String = "",
    val protocol: Int = 1,
    val version: String = "",
    val name: String = "",
    @SerialName("device_type") val deviceType: String = "pc",
    val os: String? = null,
    val capabilities: List<String> = emptyList(),
    @SerialName("free_bytes") val freeBytes: Long? = null,
    @SerialName("app_version_code") val appVersionCode: Long? = null,
    /** 2.1 (M18): the PC's clock, for `clock peer=pc offset_ms=`; null from a 2.0 PC. */
    @SerialName("time_ms") val timeMs: Long? = null,
    /** 2.3 (design §1.1): 16 hex; null from a 2.2 device. */
    val id: String? = null,
)

/** 2.1 `POST /api/v1/logs` reply (plan §2.3). */
@Serializable
data class LogsReply(
    val ok: Boolean = false,
    val stored: Int = 0,
    @SerialName("last_seq") val lastSeq: Long = 0,
    @SerialName("time_ms") val timeMs: Long? = null,
)

/** One entry of `POST /api/v1/check-batch`; `mtime` (ms) is omitted when unknown [B17]. */
@Serializable
data class CheckFile(
    val name: String,
    val size: Long,
    val mtime: Long? = null,
)

@Serializable
data class CheckBatchRequest(val files: List<CheckFile>)

@Serializable
data class CheckResult(
    val duplicate: String? = null,
    /** 2.3: where that file lies; null from a 2.2 PC. */
    val loc: FsLoc? = null,
)

@Serializable
data class CheckBatchReply(
    val ok: Boolean = false,
    val results: List<CheckResult> = emptyList(),
    @SerialName("needed_bytes") val neededBytes: Long = 0,
    @SerialName("free_bytes") val freeBytes: Long? = null,
)

/** `POST /api/v1/upload` 200 reply: result = saved | renamed | skipped. */
@Serializable
data class UploadReply(
    val result: String,
    @SerialName("saved_as") val savedAs: String = "",
    val bytes: Long = 0,
    /** 2.2 (S2): true = the PC compared the phone's SHA-256 trailer; null from a 2.1 PC. */
    val verified: Boolean? = null,
    /** 2.2 (B12): what the saved file holds, `yes|no|zeroed|unknown` (the PC's own EXIF check); null from a 2.1 PC. */
    val gps: String? = null,
    /** 2.3 (PC, also for `skipped`): where the file lies now; the delete check needs it (design §7). */
    val loc: FsLoc? = null,
    /** 2.3 (phone, TV): false = the file arrived without its date (H240). */
    @SerialName("date_kept") val dateKept: Boolean? = null,
)

/** 2.2 PC capability strings (plan §2.4). */
object PcCaps {
    const val SHA256_TRAILER = "sha256_trailer"
    const val FS = "fs"
    const val DEST = "dest"
    /** 2.3: takes files (every PC does, a 2.2 one doesn't say so). */
    const val UPLOAD = "upload"
    /** 2.3 (PC): `loc` in the answers of `upload` and `check-batch`. */
    const val LOC = "loc"
    const val SHORTCUTS = "shortcuts"

    /** The PC serves the explorer API (2.2, X1); a 2.1 PC does not (M223: the PC tab says so). */
    fun fs(info: PcInfo): Boolean = FS in info.capabilities
    /** 2.2 (X3, Ph25b): upload/check-batch take `root`+`p`, `fs/mkdir` exists. */
    fun dest(info: PcInfo): Boolean = DEST in info.capabilities

    /** The PC checks a hash trailer on uploads (2.2, S2/M209); a 2.1 PC does not (M223: send without it). */
    fun sha256Trailer(info: PcInfo): Boolean = SHA256_TRAILER in info.capabilities
}

/** Every error reply: `{"result":"error","message":…}` (+ `reason` for 507 disk_full). */
@Serializable
data class ErrorReply(
    val result: String = "error",
    val message: String? = null,
    val reason: String? = null,
    /** 2.2 (M206/M244(3)): `409 bad_name` carries the sentence the phone shows as is. */
    val text: String? = null,
    /** 2.3: `fs/shortcut` with reason `no_drive`: its letter. */
    val drive: String? = null,
)

@Serializable
data class OutFile(
    val id: Int,
    val name: String,
    val size: Long,
    val mtime: Long? = null,
    val kind: String = "other",
    val url: String,
)

@Serializable
data class OutboxList(
    val files: List<OutFile> = emptyList(),
    @SerialName("total_size") val totalSize: Long = 0,
    @SerialName("folders_ignored") val foldersIgnored: Int = 0,
    /** 2.3 (rule 0): whose list this is; set by the app, never sent. */
    @kotlinx.serialization.Transient val from: app.ferry.core.device.DeviceKey? = null,
)

/** `GET /api/v1/app` (the APK bundled with the PC program, C3). */
@Serializable
data class AppInfo(
    @SerialName("version_code") val versionCode: Long,
    @SerialName("version_name") val versionName: String,
    val size: Long,
    val sha256: String,
    val url: String,
)
