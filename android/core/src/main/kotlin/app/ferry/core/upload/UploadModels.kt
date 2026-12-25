package app.ferry.core.upload

// Types of the upload engine (plan §3.2, design §4.4). The engine itself comes in Ph2b.

interface UploadSource {
    val displayName: String

    /**
     * Throws FerryException.SourceUnreadable; a source built for the original (requireOriginal) throws
     * OriginalUnreadable and NEVER falls back to the redacted stream [PB5].
     */
    fun open(): OpenedSource

    /** Re-reads size + date once after "file changed" [B5]. */
    fun refresh(): SourceMeta
}

data class SourceMeta(val size: Long, val mtimeMs: Long?)

interface OpenedSource : java.io.Closeable {
    /** -1 = unknown */
    val length: Long
    val stream: java.io.InputStream
}

data class UploadItem(
    val id: Long,
    val source: UploadSource,
    val name: String,
    val size: Long,
    val mtimeMs: Long?,
    val original: Boolean = true,
    val skipPrecheck: Boolean = false,
    /** 2.1 (Ph14, L5, plan §2.7): what the phone knows about a photo/video (other files: batch only); null = no headers. */
    val meta: ItemMeta? = null,
    /**
     * 2.1 (Ph15, M1): set only on items restored from the send queue (`media:<id>` | `copy:pending/…` | `uri:…`,
     * plan §2.6). Such an item that can no longer be opened ends as [ItemStatus.Unreadable] and the send continues.
     */
    val ref: String? = null,
    /** 2.2 (X3, Ph27b): the chosen PC folder; null = the Ferry inbox (2.1 request, also every 2.1 PC — M223). */
    val dest: app.ferry.core.fs.FsLoc? = null,
)

/** GPS in the bytes that are sent: `X-Ferry-Gps` (plan §2.7). */
enum class Gps(val header: String) { Yes("yes"), No("no"), Removed("removed"), Unknown("unknown") }

/**
 * 2.2 (B12, design §6.2): did a saved item go without its location? The worse of the phone's and the PC's answer:
 * sent without location by choice (not the original), the phone found the tags removed (`removed`, B11), the PC
 * found them zeroed, or the PC found none in a photo the phone marked `yes`. Pure (`TransferTextTest`, engine tests).
 */
object LocationLoss {
    fun pcSaysLost(phone: Gps, pcGps: String?): Boolean =
        pcGps == "zeroed" || (pcGps == "no" && phone == Gps.Yes)

    fun lost(original: Boolean, meta: ItemMeta?): Boolean =
        !original || (meta != null && meta.media && meta.gps == Gps.Removed)
}

/**
 * Upload metadata (Ph14, PO11): [taken] = "2025-11-03 10:15:00" (local time, null = unknown); [original] = the
 * phone read the original (MediaStore + require-original); [batch] = "<id>;<i>;<n>" (i from 1).
 */
data class ItemMeta(
    val taken: String? = null,
    val gps: Gps = Gps.Unknown,
    val original: Boolean = false,
    val batch: String? = null,
    /** false = not a photo/video: only `X-Ferry-Batch` is sent. */
    val media: Boolean = true,
    /** Not sent as headers: the item came through Share → Ferry (row texts, M4) … */
    val shared: Boolean = false,
    /** … and the location may have been removed by the sharing app (evidence rule, M4). */
    val locationNote: Boolean = false,
    /** Not sent: what the Transfer screen's thumbnail loads (a content URI string), null = icon (P11). */
    val thumb: String? = null,
    /** Not sent: Ph15 (M25-C14) the shared item could not be copied while waiting → "Share again when the PC is on". */
    val shareAgain: Boolean = false,
)

sealed interface ItemStatus {
    object Waiting : ItemStatus
    object Checking : ItemStatus
    data class Sending(val sent: Long, val total: Long) : ItemStatus
    /** renamed = "Saved as x (1).jpg" */
    data class Saved(val savedAs: String, val renamed: Boolean) : ItemStatus {
        constructor(savedAs: String, renamed: Boolean, loc: app.ferry.core.fs.FsLoc?, verified: Boolean) : this(savedAs, renamed) {
            this.loc = loc
            this.verified = verified
        }

        /**
         * 2.3 (design §7): what the delete check starts from: where the file lies on the PC (null: a 2.2 PC, a phone or a TV)
         * and that the receiver compared the hash. Not part of equality: two rows saying the same are the same (B523).
         */
        var loc: app.ferry.core.fs.FsLoc? = null
            private set
        var verified: Boolean = false
            private set
    }
    /** [identical] = an identical re-send after Send anyway: final, no further button (U4). */
    data class AlreadyOnPc(val existing: String, val identical: Boolean = false) : ItemStatus {
        constructor(existing: String, identical: Boolean, loc: app.ferry.core.fs.FsLoc?) : this(existing, identical) {
            this.loc = loc
        }

        /** 2.3: as in [Saved]. */
        var loc: app.ferry.core.fs.FsLoc? = null
            private set
    }
    data class Failed(val reason: FailReason, val detail: String? = null) : ItemStatus
    object Cancelled : ItemStatus
    /** Ph15 (M1): a queued item that can't be opened any more ("Couldn't open <name> any more …"). */
    object Unreadable : ItemStatus
    data class NotSent(val reason: StopReason) : ItemStatus
}

enum class FailReason { ConnectionKeptDropping, FileChanged, CantRead, CantReadOriginal /* [PB5] */, PcError, BadRequest,
    /** 2.2 (S2): two hash mismatches; nothing was kept on the PC. */
    NotIntact,
    /** 2.2 (X3): the chosen PC folder is gone or refused (`409 bad_destination`); nothing was written. */
    BadDestination,
    /** 2.2 (M206/M244(3)): a program/script outside the Ferry inbox; detail = the PC's sentence. "Send to Ferry inbox instead". */
    ProgramRefused,
    /** 2.3: that phone doesn't allow Ferry to save files (`403 no_access`). */
    NoAccess,
    /** 2.3: a TV takes no file above 2 GB (`413 too_big`). */
    TooBig }

sealed interface StopReason {
    /** "Your PC needs 2.1 GB more free space" */
    data class DiskFull(val missingBytes: Long?) : StopReason
    /** 30 min without the PC [B20] */
    object PcNotFound : StopReason
    /** dataSync onTimeout [A6] */
    object TimeLimit : StopReason
    /** [B15] */
    object OldPc : StopReason
    object Cancelled : StopReason
    /** 2.3: the phone or TV said that Ferry was closed there (`503 closed`), and it didn't come back in time. */
    object Closed : StopReason
    /** Ph15 (M5, M14): the rest waits in the send queue for the background check (`Phase.Queued`, not failed). */
    object HandedOver : StopReason
}

/** [Queued] (Ph15, M5): finished by a hand-over: the rest is in the send queue, not failed. */
enum class Phase {
    Idle, Checking, Sending, WaitingForPc, Finished, Queued;

    /** The run is over (finished, or handed over to the send queue). */
    val ended: Boolean get() = this == Finished || this == Queued
}

data class ItemRow(
    val id: Long,
    val name: String,
    val size: Long,
    val original: Boolean,
    val status: ItemStatus,
    /** Ph14: for the row text (shared: "Original sent" / "Sent as the sharing app gave it") and the thumbnail. */
    val meta: ItemMeta? = null,
)

data class EngineState(
    val phase: Phase,
    val items: List<ItemRow>,
    val sentBytes: Long,
    val totalBytes: Long,
    val speedBps: Long,
    val etaSeconds: Long?,
    /** The name of the device this run is for; 2.3: known from the start. */
    val pcName: String?,
    val summary: Summary?,
    /** 2.3: pc | tv | phone, for the words. */
    val deviceType: String = "pc",
)

data class Summary(
    val saved: Int,
    val renamed: Int,
    val alreadyOnPc: Int,
    val savedWithoutLocation: Int,
    val failed: Int,
    val notSent: Int,
    val cancelled: Int,
    val stop: StopReason?,
    /** 2.2 (B12): of [savedWithoutLocation], the items that came through Share → Ferry (the finished screen's hint). */
    val sharedWithoutLocation: Int = 0,
    /** 2.3 (H240): files of [saved] that the phone or TV couldn't give their date. */
    val savedWithoutDate: Int = 0,
)

/**
 * 2.3 (rule 0, design §1.7): the one device a run is for, fixed when Send is tapped. A [key] without id and name = the PC
 * that isn't known yet (first send ever, PC not found): the first PC that answers becomes the device of the run.
 * After [waitLimitMs] without the device the rest goes to the PC's queue ([handsOver]) or the run ends.
 */
data class UploadTarget(
    val key: app.ferry.core.device.DeviceKey,
    /** pc | tv | phone */
    val type: String,
    val waitLimitMs: Long,
    val handsOver: Boolean,
) {
    companion object {
        /** 2.2's rules for a PC; phones and TVs: 10 minutes, and nothing is kept for later. */
        fun of(key: app.ferry.core.device.DeviceKey, type: String): UploadTarget =
            if (type == app.ferry.core.device.Device.PC) UploadTarget(key, type, 30 * 60_000L, true)
            else UploadTarget(key, type, 10 * 60_000L, false)
    }
}

data class EngineConfig(
    val workers: Int = 2,
    val bigFileBytes: Long = 256L shl 20,
    val checkChunk: Int = 500,
    val probeEveryMs: Long = 3_000,
    val rediscoverEveryMs: Long = 30_000,
    /** 2.3 (design §2.5): after `503 busy` the worker tries again so much later. */
    val busyRetryMs: Long = 5_000,
    val maxNetFailures: Int = 3,
    val cancelGraceMs: Long = 10_000,
    val progressEveryMs: Long = 250,
    val speedWindowMs: Long = 3_000,
    val diskMargin: Long = 64L shl 20,
)
