package app.ferry.ui.phone.pc

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import androidx.core.content.ContextCompat
import app.ferry.core.device.DeviceKey
import app.ferry.AppGraph
import app.ferry.core.files.FileTypes
import app.ferry.R
import app.ferry.core.FerryJson
import app.ferry.core.download.DownloadStatus
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsKind
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsSaveItem
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.ShortcutTarget
import app.ferry.core.fs.child
import app.ferry.core.model.OutFile
import app.ferry.core.model.PcCaps
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.net.ConnectionState
import app.ferry.service.Downloads
import app.ferry.service.TransferService
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.downloadText
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer

/** What instrumented tests read in-process (Ph27a): the folder shown, its listing, the last search. */
object PcProbe {
    @Volatile var loc: FsLoc? = null
    @Volatile var listing: FsListing? = null
    @Volatile var grid = false
    @Volatile var searchHits: List<List<String>>? = null
    @Volatile var selected: Set<String> = emptySet()
    @Volatile var sheetFor: String? = null
    @Volatile var refused: String? = null
}

/**
 * The phone's PC explorer (Ph27a, X1/X2/X5, design §4.1/§4.2): the connected PC's explorer API, the remembered sort
 * and last folder, Save to phone (through `TransferService`, each file verified, S2) and the `fs.*` events (B20).
 * Logged fields never hold names or paths (only the root id and the depth).
 */
object PcExplorer {
    /** The connected PC when it serves the explorer (a 2.1 PC has no `fs` capability, M223). */
    fun api(conn: ConnectionState): FerryApi? = (conn as? ConnectionState.Connected)?.takeIf { PcCaps.fs(it.info) }?.api

    /** 2.3 (rule 0): whose files the screens show; every save is for exactly this device. */
    fun device(conn: ConnectionState): DeviceKey? = (conn as? ConnectionState.Connected)?.key

    var sort: FsSort
        get() = if (AppGraph.prefs.fsSort == FsSort.Date.query) FsSort.Date else FsSort.Name
        set(v) { AppGraph.prefs.fsSort = v.query }

    /** The folder opened last, if it is one of [pc]; one kept by 2.2 says of no PC and is taken for this one's. */
    fun lastFolder(pc: DeviceKey?): FsLoc? {
        val of = AppGraph.prefs.fsLastDevice?.let { runCatching { FerryJson.decodeFromString(DeviceKey.serializer(), it) }.getOrNull() }
        if (of != null && (pc == null || !of.fits(pc.id, pc.name))) return null
        return AppGraph.prefs.fsLastFolder?.let { runCatching { FerryJson.decodeFromString(FsLoc.serializer(), it) }.getOrNull() }
    }

    fun rememberFolder(pc: DeviceKey, loc: FsLoc) {
        AppGraph.prefs.fsLastDevice = FerryJson.encodeToString(DeviceKey.serializer(), pc)
        AppGraph.prefs.fsLastFolder = FerryJson.encodeToString(FsLoc.serializer(), loc)
    }

    /** One page of [loc]; `fs.list` with the outcome. */
    suspend fun list(api: FerryApi, loc: FsLoc, sort: FsSort, offset: Int): FsListing {
        val t0 = System.currentTimeMillis()
        try {
            val l = api.fsList(loc, sort, offset)
            AppGraph.event("fs.list", "root" to loc.root, "depth" to loc.parts.size, "entries" to l.entries.size,
                "ms" to System.currentTimeMillis() - t0, "result" to "ok")
            return l
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppGraph.event("fs.list", "root" to loc.root, "depth" to loc.parts.size, "ms" to System.currentTimeMillis() - t0,
                "result" to "failed")
            AppGraph.log("pc", "list failed: $e")
            throw e
        }
    }

    fun opened(loc: FsLoc, kind: String) =
        AppGraph.event("fs.open", "root" to loc.root, "depth" to loc.parts.size, "kind" to kind, "result" to "ok")

    /** 2.3 (design §9): what a tap opens. The ending decides; a photo or video whose name has none is what its device says. */
    fun shows(e: FsEntry): FileTypes.Open {
        val t = FileTypes.of(e.name)
        return if (t != FileTypes.Open.Sheet || !e.isMedia) t else if (e.kind == FsKind.VIDEO) FileTypes.Open.Video else FileTypes.Open.Photo
    }

    fun isMedia(e: FsEntry): Boolean = !e.isFolder && !e.isShortcut && shows(e).let { it == FileTypes.Open.Photo || it == FileTypes.Open.Video }

    /** The download row of a file of [device] (its id is stable per place there, [Downloads.fsId]). */
    fun outFile(api: FerryApi, device: DeviceKey, loc: FsLoc, e: FsEntry) =
        OutFile(Downloads.fsId(device, loc), e.name, e.size, e.mtimeMs, e.kind, api.fsFileUrl(loc))

    /** Save to phone (design §4.2): files only (a folder is never saved), each verified before it is kept; from [device] or not at all. [other] = it is no PC. */
    fun save(ctx: Context, api: FerryApi, device: DeviceKey, items: List<Pair<FsLoc, FsEntry>>, other: Boolean = false) {
        val list = items.filter { !it.second.isFolder && !it.second.isShortcut }.map { (loc, e) -> FsSaveItem(outFile(api, device, loc, e), device, loc, other) }
        if (list.isEmpty()) return
        AppGraph.log("download", "save to phone: ${list.size} file(s)")
        val json = FerryJson.encodeToString(ListSerializer(FsSaveItem.serializer()), list)
        app.ferry.ui.common.withSavePermission(ctx) {
            ContextCompat.startForegroundService(
                ctx,
                Intent(ctx, TransferService::class.java).setAction(TransferService.ACTION_SAVE_FS).putExtra(TransferService.EXTRA_FILES, json),
            )
        }
    }

    /** Opens [loc] with every folder above it on the tab's stack, so Back goes up one folder (design §4.1). [device]: null = the PC. */
    fun openDeep(nav: Navigator, loc: FsLoc, device: DeviceKey? = null) {
        for (i in 0..loc.parts.size) nav.push(Screen.PcFolder(FsLoc(loc.root, loc.parts.take(i)), device))
    }

    /** 2.3 Ph51 (design §6): where the shortcut at [at] leads; [FerryException.Shortcut] says why it isn't followed. */
    suspend fun follow(api: FerryApi, at: FsLoc): ShortcutTarget = try {
        api.fsShortcut(at).also { AppGraph.event("shortcut", "result" to "ok") }
    } catch (e: FerryException.Shortcut) {
        AppGraph.event("shortcut", "result" to e.reason)
        throw e
    }

    /** The entry of the file at [loc] as its own folder lists it (size and date are needed to save or play it), or null. */
    suspend fun entry(api: FerryApi, loc: FsLoc): FsEntry? {
        val dir = loc.parent() ?: return null
        var got = 0
        while (true) {
            val l = list(api, dir, FsSort.Name, got)
            l.entries.firstOrNull { dir.child(it) == loc }?.let { return it }
            got += l.entries.size
            if (l.entries.isEmpty() || got >= l.total) return null
        }
    }

    /** The row's line for a Save-to-phone download; a finished one names where it went. */
    fun statusText(res: Resources, st: DownloadStatus?, f: OutFile): String? =
        if (st is DownloadStatus.Done) res.getString(R.string.pc_saved_as, st.savedAs) else downloadText(res, st, f, AppGraph.downloads.other(f.id)?.ifBlank { res.getString(R.string.received_unknown) })

    fun icon(kind: String): Int = when (kind) {
        FsKind.FOLDER -> R.drawable.ic_folder
        FsKind.PHOTO -> R.drawable.ic_photo
        FsKind.VIDEO -> R.drawable.ic_movie
        FsKind.PDF -> R.drawable.ic_picture_as_pdf
        FsKind.TEXT -> R.drawable.ic_description
        FsKind.BOOK -> R.drawable.ic_menu_book
        FsKind.APK -> R.drawable.ic_android
        FsKind.SHORTCUT -> R.drawable.ic_shortcut
        else -> R.drawable.ic_draft
    }
}
