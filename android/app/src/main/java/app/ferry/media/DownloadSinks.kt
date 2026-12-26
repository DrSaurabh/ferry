package app.ferry.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import app.ferry.AppGraph
import app.ferry.core.download.DownloadSink
import app.ferry.core.download.FileSink
import app.ferry.core.files.FileNames
import app.ferry.core.files.FileTypes
import app.ferry.core.files.FreeNames
import app.ferry.core.fs.Placed
import app.ferry.core.model.OutFile
import app.ferry.core.net.FerryException
import app.ferry.install.ApkInstaller
import app.ferry.ui.common.PermissionPlanner
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Where outbox downloads go (design §4.5, plan §4.7) [A16] [B7]:
 * - phone, API 29+: a new MediaStore Downloads entry in `Download/Ferry` with `IS_PENDING = 1`, published only when
 *   complete (MediaStore picks "name (1).ext" on a clash, so nothing is ever overwritten); deleted on any failure;
 * - TV APKs [PB18]: `filesDir/apk/<outbox id>.apk` (the PC's name is never used as a path), Ph8a wires the dialog;
 * - phone, API 25–28 (2.3): [PublicFileSink], through Ferry's own folder, with the storage permission;
 * Every sink is created only after the start-up cleanup has finished [PB16].
 */
object DownloadSinks {
    const val RELATIVE_PATH = "Download/Ferry"

    /**
     * 2.2 Save to phone (design §4.2): photos and videos go to the gallery (`Pictures/Ferry`, `Movies/Ferry`), other
     * files to `Download/Ferry`. [collection] is resolved lazily (the MediaStore URIs need API 29 for Downloads).
     */
    enum class Place(val relativePath: String) {
        Downloads(RELATIVE_PATH), Pictures("Pictures/Ferry"), Movies("Movies/Ferry");

        @RequiresApi(29)
        fun collection(): Uri = when (this) {
            Downloads -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            Pictures -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            Movies -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        /** 2.3, Android 7.1 to 9: the folder itself. */
        @Suppress("DEPRECATION")
        fun folder(): File = File(Environment.getExternalStorageDirectory(), relativePath)

        companion object {
            /** By `fs/list` kind (photo / video / anything else). */
            fun forKind(kind: String): Place = when (kind) {
                "photo" -> Pictures
                "video" -> Movies
                else -> Downloads
            }

            /**
             * 2.3 (design §3.2): where a received file goes, by its ending. MediaStore refuses a gallery row whose type is
             * not image or video: such a file goes to Downloads.
             */
            fun forName(name: String): Place {
                val mime = mimeFor(name)
                return when (FileTypes.of(name)) {
                    FileTypes.Open.Photo -> if (mime.startsWith("image/")) Pictures else Downloads
                    FileTypes.Open.Video -> if (mime.startsWith("video/")) Movies else Downloads
                    else -> Downloads
                }
            }
        }
    }
    private const val MARGIN = 50L * 1000 * 1000 // free-space margin [A16]

    /** 2.3: one file at a time gets its place on this phone, whoever brings it (a sender, Save to phone, the outbox). */
    internal val placing = Any()

    /** 2.3: Android 7.1 to 9 need the storage permission to save; from Android 10 on none is needed. */
    fun mayWrite(ctx: Context): Boolean = Build.VERSION.SDK_INT >= 29 ||
        ctx.checkSelfPermission(PermissionPlanner.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** The queue's sink factory on the phone (runs on the queue's IO coroutine). */
    fun forPhone(ctx: Context): (OutFile) -> DownloadSink = { f ->
        awaitCleanup()
        checkSpace(publicDownloads(), f.size)
        sink(ctx, f.name, Place.Downloads, f.mtime)
    }

    /** 2.2 Save to phone from the PC explorer (design §4.2): the gallery for photos/videos, Downloads otherwise. */
    fun forPhoneFs(ctx: Context): (OutFile) -> DownloadSink = { f ->
        awaitCleanup()
        checkSpace(publicDownloads(), f.size)
        val mime = mimeFor(f.name)
        // MediaStore refuses a gallery row whose type is not image/* or video/*: such a file goes to Downloads.
        val place = Place.forKind(f.kind).takeIf { mime.startsWith("image/") || mime.startsWith("video/") } ?: Place.Downloads
        sink(ctx, f.name, place, f.mtime)
    }

    /** The one way a file gets into the phone's public folders (2.3: Save to phone and `PublicReceiver` alike). */
    fun sink(ctx: Context, name: String, place: Place, mtimeMs: Long?): PlacingSink = when {
        Build.VERSION.SDK_INT >= 29 -> MediaStoreDownloadSink(ctx.applicationContext, name, mimeFor(name), place, mtimeMs)
        mayWrite(ctx) -> PublicFileSink(ctx.applicationContext, FileNames.clean(name), place, mtimeMs)
        else -> throw SecurityException("no storage permission")
    }

    /** A TV/outbox APK into Ferry's own folder (`filesDir/apk/<id>.apk`) [PB18]. */
    fun apkFile(ctx: Context, f: OutFile): File = File(File(ctx.filesDir, "apk"), "${f.id}.apk")

    fun forApk(ctx: Context): (OutFile) -> DownloadSink = { f ->
        awaitCleanup()
        checkSpace(ctx.filesDir, f.size)
        FileSink(apkFile(ctx, f))
    }

    internal fun awaitCleanup() {
        val c = AppGraph.cleanup
        if (!c.isCompleted) runBlocking { c.await() } // short, on the queue's IO thread [PB16]
    }

    @Suppress("DEPRECATION")
    private fun publicDownloads(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    /** `StatFs(dir).availableBytes < size + 50 MB` → NotEnoughSpace [A16]. */
    fun checkSpace(dir: File, size: Long) {
        val free = try {
            StatFs(if (dir.exists()) dir.path else Environment.getExternalStorageDirectory().path).availableBytes
        } catch (e: IllegalArgumentException) {
            return // can't tell: the write itself still reports a full disk (B58)
        }
        if (free < size + MARGIN) throw FerryException.NotEnoughSpace(size + MARGIN, free)
    }

    fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext == "apk") return ApkInstaller.APK_MIME
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    /**
     * Deletes Ferry's **own** leftover `IS_PENDING = 1` rows (2.3: named by their owner; with "All files access" Android would
     * let Ferry delete other apps' files, too, rule 0) in `Download/Ferry` (a download cut off by a process death)
     * [B7]. Pending rows are only visible with `QUERY_ARG_MATCH_PENDING` (API 30+) or `setIncludePending` (API 29)
     * [PR4]. Returns how many were deleted.
     */
    fun cleanupLeftovers(ctx: Context): Int = if (Build.VERSION.SDK_INT >= 29) cleanupPending(ctx) else PublicFileSink.cleanup(ctx)

    @RequiresApi(29)
    private fun cleanupPending(ctx: Context): Int {
        val cr = ctx.contentResolver
        var total = 0
        for (place in Place.values()) { // 2.2: also the gallery folders of Save to phone
            val ids = try {
                pendingIds(ctx, cr, place)
            } catch (e: Exception) {
                AppGraph.log("download", "leftover query failed (${place.relativePath}): $e")
                continue
            }
            var n = 0
            for (id in ids) {
                try {
                    n += cr.delete(ContentUris.withAppendedId(place.collection(), id), null, null)
                } catch (e: Exception) {
                    AppGraph.log("download", "leftover $id not deleted: $e")
                }
            }
            if (n > 0) AppGraph.log("download", "deleted $n unfinished download(s) in ${place.relativePath}")
            total += n
        }
        return total
    }

    @RequiresApi(29)
    private fun pendingIds(ctx: Context, cr: ContentResolver, place: Place): List<Long> {
        val sel = "${MediaStore.MediaColumns.IS_PENDING} = 1 AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?"
        val args = arrayOf("${place.relativePath}/%", ctx.packageName)
        val proj = arrayOf(MediaStore.MediaColumns._ID)
        val c = if (Build.VERSION.SDK_INT >= 30) {
            cr.query(
                place.collection(), proj,
                Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sel)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                },
                null,
            )
        } else {
            @Suppress("DEPRECATION")
            cr.query(MediaStore.setIncludePending(place.collection()), proj, sel, args, null)
        }
        val ids = mutableListOf<Long>()
        c?.use { while (it.moveToNext()) ids += it.getLong(0) }
        return ids
    }
}

/**
 * One download into a fresh MediaStore Downloads row (API 29+, design §4.5): inserted with `IS_PENDING = 1` in
 * `Download/Ferry`; the stream syncs the file in `close()`; [commit] (only after close [PB17]) publishes it and
 * returns the name MediaStore chose ("report (1).pdf" on a clash); [abort] deletes the row and its file [B7].
 */
@RequiresApi(29)
class MediaStoreDownloadSink(
    private val ctx: Context,
    private val name: String,
    private val mime: String,
    /** 2.2 (design §4.2): Pictures/Movies for Save to phone of photos/videos. */
    private val place: DownloadSinks.Place = DownloadSinks.Place.Downloads,
    /** 2.3: the file's own date; null = the sender knows none. */
    private val mtimeMs: Long? = null,
) : PlacingSink {
    private var uri: Uri? = null

    /**
     * 2.3 (rule 0, B531): a file arrives under a name of its own and gets the real one in [place], under the lock. Two files of
     * one name that arrive at once got the same row on Android 16 (both written into one file).
     * **Not on Android 10:** there a new name for a row replaces a file that has it already. So the real name is reserved
     * at the start ([reserve]) and never changed.
     */
    private val arriving = "ferry-" + java.util.UUID.randomUUID() + name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }

    /** From then on [abort] has nothing to take back: [uri] is a finished file, perhaps one that was there before. */
    private var placed = false

    override var dateKept = true
        private set

    override fun open(): OutputStream {
        val cr = ctx.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, arriving)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, place.relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val pfd = if (ANDROID_10) synchronized(DownloadSinks.placing) { reserve(cr, v) } else {
            val u = cr.insert(place.collection(), v) ?: throw IOException("MediaStore refused the new download")
            uri = u
            cr.openFileDescriptor(u, "w") ?: throw IOException("cannot open $u")
        }
        val out = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
        return object : OutputStream() {
            private var closed = false
            override fun write(b: Int) = out.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun flush() = out.flush()
            override fun close() {
                if (closed) return
                closed = true
                try {
                    out.flush()
                    out.fd.sync()
                } finally {
                    out.close()
                }
            }
        }
    }

    /** Android 10: the real name now; the empty file is there before the next one looks for its name. */
    private fun reserve(cr: ContentResolver, v: ContentValues): ParcelFileDescriptor {
        var problem: Exception? = null
        for (i in 0..MAX_DATED) {
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, if (i == 0) name else FreeNames.dated(name, System.currentTimeMillis(), i - 1))
            val u = try {
                cr.insert(place.collection(), v)
            } catch (e: IllegalStateException) { // no free number left
                problem = e
                null
            } ?: continue
            uri = u
            return cr.openFileDescriptor(u, "w") ?: throw IOException("cannot open $u")
        }
        throw IOException("MediaStore refused the new download", problem)
    }

    override fun place(sha256: String?): Placed = synchronized(DownloadSinks.placing) {
        val u = uri ?: throw IOException("nothing to publish")
        val cr = ctx.contentResolver
        if (sha256 != null) sameFile(cr, u, sha256)?.let { (there, theirName) ->
            abort()
            uri = there
            placed = true
            return Placed("skipped", theirName, true)
        }
        setDate(cr, u) // before publishing: MediaStore then takes the file's date over (proof 2)
        publish(cr, u)
        placed = true
        val now = cr.query(u, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: name
        Placed(if (now == name) "saved" else "renamed", now, dateKept)
    }

    /** MediaStore finds "name (1)" itself, but gives up after about 32 of them: then the name gets the time, too. */
    private fun publish(cr: ContentResolver, u: Uri) {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
            if (!ANDROID_10) put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        }
        if (ANDROID_10) {
            if (cr.update(u, v, null, null) != 1) throw IOException("$u can't be published")
            return
        }
        var problem: Exception? = null
        for (i in 0..MAX_DATED) {
            if (i > 0) v.put(MediaStore.MediaColumns.DISPLAY_NAME, FreeNames.dated(name, System.currentTimeMillis(), i - 1))
            try {
                if (cr.update(u, v, null, null) == 1) return
            } catch (e: Exception) {
                problem = e
            }
        }
        throw IOException("$u can't be published", problem)
    }

    /** `DATE_MODIFIED` can't be written; the date of our own pending file can (Android 10 to 16, proof 2). */
    private fun setDate(cr: ContentResolver, u: Uri) {
        val ms = mtimeMs ?: return
        dateKept = try {
            @Suppress("DEPRECATION")
            val path = cr.query(u, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            path != null && File(path).let { it.setLastModified(ms) && it.lastModified() / 1000 == ms / 1000 }
        } catch (e: Exception) {
            false
        }
    }

    /** The same bytes are there already under this name, or under one that was made from it. */
    private fun sameFile(cr: ContentResolver, own: Uri, sha256: String): Pair<Uri, String>? {
        val size = cr.openFileDescriptor(own, "r")?.use { it.statSize } ?: return null
        val rows = ArrayList<Pair<Uri, String>>()
        cr.query(place.collection(), arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.SIZE} = ?", arrayOf(place.relativePath + "/", "$size"), null)?.use {
            while (it.moveToNext()) rows += ContentUris.withAppendedId(place.collection(), it.getLong(0)) to (it.getString(1) ?: continue)
        }
        return rows.firstOrNull { (u, n) ->
            u != own && FreeNames.madeFrom(name, n) && try {
                cr.openInputStream(u)?.use { FreeNames.sha256(it) } == sha256
            } catch (e: Exception) { // not ours to read (an earlier installation's): then it is another file
                false
            }
        }
    }

    override fun abort() {
        if (placed) return
        val u = uri ?: return
        uri = null
        try {
            ctx.contentResolver.delete(u, null, null)
        } catch (e: Exception) {
            AppGraph.log("download", "could not delete unfinished $u: $e") // the start-up cleanup retries [B7]
        }
    }

    override fun openUri(): String = uri?.toString().orEmpty()

    private companion object {
        const val MAX_DATED = 200
        val ANDROID_10 = Build.VERSION.SDK_INT == 29
    }
}
