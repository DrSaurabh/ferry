package app.ferry.media

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import app.ferry.AppGraph
import app.ferry.core.upload.Gps
import app.ferry.core.upload.ItemMeta
import app.ferry.core.upload.UploadTarget
import app.ferry.service.TransferService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A photo/video chosen in Ferry's picker (MediaStore `_ID`). */
data class MediaPick(val id: Long, val isVideo: Boolean)

sealed interface SendRequest {
    data class Picks(val picks: List<MediaPick>) : SendRequest
    /** Share → Ferry or "Send other files" (SAF); [source] is "share" or "documents" (log only). */
    data class Uris(val uris: List<Uri>, val source: String) : SendRequest
}

/**
 * One file ready for the service (plan §4.7): [uri] is what the service opens (with `setRequireOriginal` when
 * [requireOriginal]); [original] = false means "Send without location" was chosen [H19]; [unreadable] items fail
 * with "Can't read this file any more" in the engine.
 */
data class PreparedItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    val mtimeMs: Long?,
    val requireOriginal: Boolean,
    val original: Boolean = true,
    val unreadable: Boolean = false,
    /** Ph14: upload headers + row texts + thumbnail; null for files that are not photos/videos. */
    val meta: ItemMeta? = null,
    /** Ph15: set when restored from the send queue (`media:` / `copy:` / `uri:`), see `QueueItems`. */
    val ref: String? = null,
    /** 2.2 (X3, Ph27b): the chosen PC folder; null = the Ferry inbox. */
    val dest: app.ferry.core.fs.FsLoc? = null,
)

data class Prepared(
    val items: List<PreparedItem>,
    /** Ids of the photos/videos whose original could not be opened: ask "Allow / Send without location" first. */
    val needsLocationChoice: List<Long>,
    /** An image/video arrived through a provider Ferry could not map to MediaStore [A19]. */
    val loseLocationNote: Boolean = false,
    /** Content URIs whose read grant rides on the service's start intent (share / documents) [A5] [B19]. */
    val grantUris: List<Uri> = emptyList(),
)

/**
 * The UI-side entry point for every send (plan §4.3, §4.4 [PB5] [PA10]): [prepare] builds the items and probes each
 * original on `Dispatchers.IO`; the caller shows the location choice if needed ([withoutLocation] or ask for the
 * permission and prepare again); then [start] hands the items to `TransferService`. The service never has to decide
 * anything about locations.
 */
object SendCoordinator {
    suspend fun prepare(ctx: Context, req: SendRequest): Prepared = withContext(Dispatchers.IO) {
        val f = UploadItemFactory(ctx.applicationContext, AppGraph.transfers::newId)
        val hasLocation = f.hasLocationPermission()
        val ones = when (req) {
            is SendRequest.Picks -> req.picks.map { f.fromPick(it, hasLocation) }
            is SendRequest.Uris -> req.uris.map { f.fromUri(it, hasLocation) }
        }
        // One batch id per send for the PC's summary line (M10): "<id>;<i>;<n>" on every photo/video.
        val batchId = ItemMetaRules.newBatchId()
        val count = ones.size
        val items = ones.mapIndexed { i, o -> o.item.copy(meta = (o.item.meta ?: ItemMeta(media = false)).copy(batch = ItemMetaRules.batch(batchId, i, count))) }
        val grants = if (req is SendRequest.Uris) req.uris.filter { it.scheme == "content" } else emptyList()
        AppGraph.log("send", "prepared ${ones.size} item(s) from ${req.javaClass.simpleName}; location choice for " +
            "${ones.count { it.needsChoice }}; location permission=$hasLocation")
        Prepared(items, ones.filter { it.needsChoice }.map { it.item.id }, ones.any { it.loseLocation }, grants)
    }

    /** "Send without location": those items go on the plain (redacted) URI and count as "Saved without location". */
    fun withoutLocation(p: Prepared): Prepared {
        val ids = p.needsLocationChoice.toHashSet()
        return p.copy(
            items = p.items.map {
                if (it.id in ids) it.copy(original = false, requireOriginal = false, meta = it.meta?.copy(gps = Gps.Removed, original = false))
                else it
            },
            needsLocationChoice = emptyList(),
        )
    }

    /**
     * Hands the items over in-process [CP8] and starts the service from the visible screen [A6]. 2.3 (rule 0): [target] = the
     * device that was shown when Send was tapped; from here on nothing changes it.
     */
    fun start(ctx: Context, p: Prepared, dest: app.ferry.core.fs.FsLoc? = null, target: UploadTarget = AppGraph.pcTarget()) {
        require(p.needsLocationChoice.isEmpty()) { "location choice not made" }
        if (p.items.isEmpty()) return
        // 2.2 (X3): every item of this send goes to [dest] (null = the Ferry inbox, also for a 2.1 PC — M223).
        val token = AppGraph.transfers.handOver(if (dest == null) p.items else p.items.map { it.copy(dest = dest) }, target, dest)
        val i = Intent(ctx, TransferService::class.java)
            .setAction(TransferService.ACTION_SEND_PICKS)
            .putExtra(TransferService.EXTRA_TOKEN, token)
        if (p.grantUris.isNotEmpty()) {
            val clip = ClipData.newRawUri("ferry", p.grantUris[0])
            for (u in p.grantUris.drop(1)) clip.addItem(ClipData.Item(u))
            val withGrant = Intent(i).apply {
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                ContextCompat.startForegroundService(ctx, withGrant)
                AppGraph.log("send", "service started with the read grant for ${p.grantUris.size} URI(s)")
                return
            } catch (e: SecurityException) {
                // A provider that does not let Ferry pass its grant on: those files are read while the process
                // lives (in-process hand-over); nothing is lost, the engine marks unreadable ones as failed.
                AppGraph.log("send", "grant forwarding refused: $e")
            }
        }
        ContextCompat.startForegroundService(ctx, i)
    }

    fun sendAnyway(ctx: Context, runId: Long, ids: Collection<Long>) = action(ctx, TransferService.ACTION_SEND_ANYWAY) {
        putExtra(TransferService.EXTRA_RUN, runId).putExtra(TransferService.EXTRA_IDS, ids.toLongArray())
    }

    fun retry(ctx: Context, runId: Long) = action(ctx, TransferService.ACTION_RETRY) { putExtra(TransferService.EXTRA_RUN, runId) }

    /** 2.2 (M244(3)): "Send to Ferry inbox instead" on refused-program rows. */
    fun sendToInbox(ctx: Context, runId: Long, ids: Collection<Long>) = action(ctx, TransferService.ACTION_SEND_TO_INBOX) {
        putExtra(TransferService.EXTRA_RUN, runId).putExtra(TransferService.EXTRA_IDS, ids.toLongArray())
    }

    fun cancel(ctx: Context, runId: Long) = action(ctx, TransferService.ACTION_CANCEL) { putExtra(TransferService.EXTRA_RUN, runId) }

    /** The waiting banner's Cancel: this one queue ([queue] = its file key). */
    fun cancelQueue(ctx: Context, queue: String) = action(ctx, TransferService.ACTION_CANCEL_QUEUE) { putExtra(TransferService.EXTRA_QUEUES, arrayOf(queue)) }

    private fun action(ctx: Context, action: String, extras: Intent.() -> Unit = {}) {
        ContextCompat.startForegroundService(ctx, Intent(ctx, TransferService::class.java).setAction(action).apply(extras))
    }
}
