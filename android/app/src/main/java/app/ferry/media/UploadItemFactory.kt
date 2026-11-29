package app.ferry.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.ferry.AppGraph
import app.ferry.core.upload.Gps
import app.ferry.core.upload.ItemMeta
import app.ferry.core.upload.SourceMeta
import app.ferry.core.upload.UploadSource
import app.ferry.ui.common.PermissionPlanner
import java.io.File

/**
 * Builds [PreparedItem]s (design §4.3, plan §4.7). Runs only inside `SendCoordinator.prepare()` on `Dispatchers.IO`,
 * before the service starts [PB5].
 *
 * - MediaStore items: on API 29+ with "photo location" access the original is **probed by opening**
 *   `setRequireOriginal(uri)`; no permission or a failed open → the item needs the location choice [A2] [B6].
 *   Size = length of the opened descriptor, else `SIZE` [B5]; date = `DATE_MODIFIED` × 1000 only if > 0 [B17].
 * - Share / SAF URIs: [ShareResolver] (2.1 Ph14, design §5.2 + M4) finds the MediaStore row (steps 1–3); not
 *   resolvable → the shared stream; size unknown → asset length → copy into `cacheDir/share/` [design §4.3].
 * - Every photo/video gets an [ItemMeta] (taken, GPS, original; L5 headers, PO11).
 */
class UploadItemFactory(private val ctx: Context, private val newId: () -> Long) {
    private val cr: ContentResolver = ctx.contentResolver
    private val sdk = Build.VERSION.SDK_INT

    class One(val item: PreparedItem, val needsChoice: Boolean, val loseLocation: Boolean = false)

    fun hasLocationPermission(): Boolean {
        val p = PermissionPlanner.locationPermission(sdk) ?: return false
        return ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    }

    private val lookup = MediaStoreLookup(ctx)

    fun fromPick(p: MediaPick, hasLocation: Boolean): One {
        val base = if (p.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return fromMedia(ContentUris.withAppendedId(base, p.id), hasLocation, p.isVideo, shared = false)
    }

    /**
     * Share / SAF URIs (design §5.2 + M4, Ph14): [ShareResolver] finds the MediaStore row; with "photo location"
     * access the original is opened (never the location question); without it the 2.0 question stays (§5.2 step 5).
     * Not resolvable, or the original can't be opened → the shared stream as it is, with the evidence note.
     */
    fun fromUri(uri: Uri, hasLocation: Boolean): One {
        val res = try {
            ShareResolver.resolve(uri.toString(), lookup)
        } catch (e: Exception) {
            AppGraph.log("send", "share resolve failed: $e")
            null
        }
        val shape = ShareResolver.shape(uri.toString())
        val ref = res?.ref
        val media: Uri? = ref?.let { lookup.canonical(it) }
        var result = "as_shared"
        var one: One? = null
        if (media != null && openLength(media) != null) {
            val m = fromMedia(media, hasLocation, ref!!.kind == ShareResolver.Kind.Video, shared = true)
            // With the permission and an original that will not open: send as shared, no question (§5.2 step 4).
            if (!(hasLocation && m.needsChoice)) {
                one = m
                result = if (m.item.requireOriginal || sdk < 29) "original" else "location_choice"
            }
        }
        AppGraph.event(
            "share.resolve", "step" to (res?.step ?: "error"), "result" to result, "candidates" to (res?.candidates ?: 0),
            "sizes_equal" to res?.sizesEqual, "gps_in_stream" to res?.gpsInStream, "scheme" to shape.scheme,
            "authority" to shape.authority, "path_shape" to ShareResolver.pathShape(shape),
        )
        if (one != null) return one
        return asShared(uri, res?.note == true, res?.gpsInStream)
    }

    private fun asShared(uri: Uri, note: Boolean, gpsInStream: Boolean?): One {
        val mime = try { cr.getType(uri) } catch (e: Exception) { null }
        val visual = mime != null && (mime.startsWith("image/") || mime.startsWith("video/"))
        val lose = note // M4: only with evidence (camera photo, no GPS, not resolved)
        val m = queryMeta(uri, media = false)
        val name = m?.name ?: uri.lastPathSegment ?: "file"
        val meta = if (!visual) null else {
            val exif = if (mime!!.startsWith("image/")) readExif(uri) else null
            ItemMeta(
                taken = exif?.let { ItemMetaRules.taken(it.original, it.dateTime, null) },
                gps = if (mime.startsWith("image/")) ItemMetaRules.photoGps(exif?.gps ?: gpsInStream, false) else Gps.Unknown,
                original = false, shared = true, locationNote = note,
            )
        }
        val size = m?.size?.takeIf { it >= 0 } ?: assetLength(uri)
        if (size != null) {
            return One(PreparedItem(newId(), uri, name, size, m?.mtimeMs, requireOriginal = false, meta = meta), false, lose)
        }
        // Size unknown (some cloud providers): copy into the cache and send the copy.
        val id = newId()
        val copy = File(File(ctx.cacheDir, SHARE_CACHE).apply { mkdirs() }, "$id-" + name.replace(Regex("[/\\\\:]"), "_"))
        return try {
            cr.openInputStream(uri)!!.use { input -> copy.outputStream().use { input.copyTo(it) } }
            One(PreparedItem(id, Uri.fromFile(copy), name, copy.length(), m?.mtimeMs, requireOriginal = false, meta = meta), false, lose)
        } catch (e: Exception) {
            copy.delete()
            AppGraph.log("send", "can't read $uri: $e")
            One(PreparedItem(id, uri, name, 0, null, requireOriginal = false, unreadable = true), false)
        }
    }

    private fun fromMedia(uri: Uri, hasLocation: Boolean, isVideo: Boolean, shared: Boolean): One {
        val m = queryMeta(uri, media = true)
        var size: Long? = null
        var originalOpened = false
        if (Build.VERSION.SDK_INT >= 29 && hasLocation) {
            val s = openLength(MediaStore.setRequireOriginal(uri))
            if (s != null) {
                originalOpened = true
                if (s >= 0) size = s
            }
        }
        val needs = PermissionPlanner.needsLocationChoice(sdk, hasLocation, originalOpened)
        if (size == null) size = openLength(uri)?.takeIf { it >= 0 }
        if (size == null) size = m?.size
        val name = m?.name ?: uri.lastPathSegment ?: "file"
        if (size == null) {
            AppGraph.log("send", "can't read $uri")
            return One(PreparedItem(newId(), uri, name, 0, null, requireOriginal = false, unreadable = true), false)
        }
        val requireOriginal = Build.VERSION.SDK_INT >= 29 && originalOpened
        val original = requireOriginal || sdk < 29
        val read = if (requireOriginal) MediaStore.setRequireOriginal(uri) else uri
        val meta = try {
            if (isVideo) {
                ItemMeta(
                    taken = ItemMetaRules.taken(null, null, m?.takenMs),
                    gps = ItemMetaRules.videoGps(videoLocation(read), original, false),
                    original = original, shared = shared, thumb = "video:" + ContentUris.parseId(uri),
                )
            } else {
                val exif = readExif(read)
                ItemMeta(
                    taken = ItemMetaRules.taken(exif?.original, exif?.dateTime, m?.takenMs),
                    // Without the original (question still to come) the redacted bytes say nothing about GPS.
                    gps = if (original) ItemMetaRules.photoGps(exif?.gps, false) else Gps.Unknown,
                    original = original, shared = shared, thumb = "image:" + ContentUris.parseId(uri),
                )
            }
        } catch (e: Exception) {
            AppGraph.log("send", "meta for $uri failed: $e")
            ItemMeta(original = original, shared = shared)
        }
        return One(PreparedItem(newId(), uri, name, size, m?.mtimeMs, requireOriginal, meta = meta), needs)
    }

    private class Exif(val original: String?, val dateTime: String?, val gps: Boolean?, val makeModel: Boolean)

    /** Platform ExifInterface on the stream (CP116); null when the bytes have no readable EXIF. */
    private fun readExif(uri: Uri): Exif? = try {
        cr.openInputStream(uri)?.use { input ->
            val e = ExifInterface(input)
            Exif(
                e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), e.getAttribute(ExifInterface.TAG_DATETIME),
                e.getLatLong(FloatArray(2)),
                e.getAttribute(ExifInterface.TAG_MAKE) != null || e.getAttribute(ExifInterface.TAG_MODEL) != null,
            )
        }
    } catch (e: Exception) {
        null
    }

    private fun videoLocation(uri: Uri): String? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
        } catch (e: Exception) {
            null
        } finally {
            try { r.release() } catch (e: Exception) {}
        }
    }

    /** [ShareResolver.MediaLookup] over MediaStore (Ph14, M4). */
    private inner class MediaStoreLookup(private val c: Context) : ShareResolver.MediaLookup {
        private val files = MediaStore.Files.getContentUri("external")

        fun canonical(r: ShareResolver.Ref): Uri = ContentUris.withAppendedId(
            if (r.kind == ShareResolver.Kind.Video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, r.id)

        private fun kind(t: Int): ShareResolver.Kind? = when (t) {
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> ShareResolver.Kind.Image
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> ShareResolver.Kind.Video
            else -> null
        }

        override fun kindOf(id: Long): ShareResolver.Kind? = try {
            cr.query(files, arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE), "${MediaStore.MediaColumns._ID} = ?",
                arrayOf(id.toString()), null)?.use { if (it.moveToFirst()) kind(it.getInt(0)) else null }
        } catch (e: Exception) {
            null
        }

        override fun mediaUri(uri: String): ShareResolver.Ref? {
            if (Build.VERSION.SDK_INT < 29) return null
            return try {
                val u = Uri.parse(uri)
                if (!DocumentsContract.isDocumentUri(c, u)) return null
                val m = MediaStore.getMediaUri(c, u) ?: return null // [PR3]
                val id = ContentUris.parseId(m)
                kindOf(id)?.let { ShareResolver.Ref(id, it) }
            } catch (e: Throwable) {
                null
            }
        }

        override fun dataPath(uri: String): ShareResolver.Ref? = try {
            val path = cr.query(Uri.parse(uri), arrayOf("_data"), null, null, null)?.use { cur ->
                if (cur.moveToFirst()) cur.str(0) else null
            }
            if (path == null) null else cr.query(files, arrayOf(MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE),
                "_data = ?", arrayOf(path), null)?.use { cur ->
                if (!cur.moveToFirst()) null else kind(cur.getInt(1))?.let { ShareResolver.Ref(cur.getLong(0), it) }
            }
        } catch (e: Throwable) {
            null
        }

        override fun stream(uri: String): ShareResolver.StreamFacts? {
            val u = Uri.parse(uri)
            val m = queryMeta(u, media = u.authority == MediaStore.AUTHORITY && !uri.contains("/picker"))
            val mime = try { cr.getType(u) } catch (e: Exception) { null }
            val exif = if (mime == null || mime.startsWith("image/")) readExif(u) else null
            return ShareResolver.StreamFacts(
                m?.name, m?.size, exif?.let { ShareResolver.exifDate(it.original) ?: ShareResolver.exifDate(it.dateTime) },
                exif?.makeModel == true, exif?.gps,
            )
        }

        override fun candidates(name: String, size: Long): List<ShareResolver.Candidate> = try {
            cr.query(files, arrayOf(MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.SIZE} = ? AND " +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, " +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})",
                arrayOf(name, size.toString()), null)?.use { cur ->
                val out = ArrayList<ShareResolver.Candidate>()
                while (cur.moveToNext()) {
                    val k = kind(cur.getInt(1)) ?: continue
                    val ref = ShareResolver.Ref(cur.getLong(0), k)
                    // The date taken as the photo's own EXIF says it (no time-zone guessing, B146); videos: unknown.
                    val taken = if (k == ShareResolver.Kind.Image) readExif(canonical(ref))?.let {
                        ShareResolver.exifDate(it.original) ?: ShareResolver.exifDate(it.dateTime)
                    } else null
                    out += ShareResolver.Candidate(ref, taken)
                }
                out
            } ?: emptyList()
        } catch (e: Exception) {
            AppGraph.log("send", "share candidates query failed: $e")
            emptyList()
        }

        override fun size(ref: ShareResolver.Ref): Long? = queryMeta(canonical(ref), media = true)?.size
    }

    /** The service's source for one item. */
    fun sourceFor(p: PreparedItem): UploadSource =
        if (p.unreadable) UnreadableSource(p.name)
        else ContentUploadSource(cr, p.uri, p.requireOriginal, p.name) { refresh(p) }

    /** [B5] size and date again after "file changed while sending". */
    private fun refresh(p: PreparedItem): SourceMeta {
        if (p.uri.scheme == ContentResolver.SCHEME_FILE) {
            val f = File(p.uri.path!!)
            return SourceMeta(f.length(), f.lastModified().takeIf { it > 0 })
        }
        val m = queryMeta(p.uri, isMedia(p.uri))
        val opened = if (p.requireOriginal && Build.VERSION.SDK_INT >= 29) openLength(MediaStore.setRequireOriginal(p.uri)) else openLength(p.uri)
        val size = opened?.takeIf { it >= 0 } ?: m?.size ?: throw java.io.FileNotFoundException(p.uri.toString())
        return SourceMeta(size, m?.mtimeMs)
    }

    private class Meta(val name: String?, val size: Long?, val mtimeMs: Long?, val takenMs: Long? = null)

    private fun queryMeta(uri: Uri, media: Boolean): Meta? = try {
        if (media) {
            cr.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED, DATE_TAKEN), null, null, null)?.use { c ->
                if (!c.moveToFirst()) null
                else Meta(c.str(0), c.long(1), c.long(2)?.takeIf { it > 0 }?.times(1000), c.long(3)?.takeIf { it > 0 })
            }
        } else {
            cr.query(uri, null, null, null, null)?.use { c ->
                if (!c.moveToFirst()) null
                else Meta(
                    c.str(c.getColumnIndex(OpenableColumns.DISPLAY_NAME)),
                    c.long(c.getColumnIndex(OpenableColumns.SIZE)),
                    c.long(c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED))?.takeIf { it > 0 },
                )
            }
        }
    } catch (e: Exception) {
        AppGraph.log("send", "query $uri failed: $e")
        null
    }

    /** Opens and closes the descriptor: its length (−1 = unknown), or null if it can't be opened. */
    private fun openLength(uri: Uri): Long? = try {
        cr.openFileDescriptor(uri, "r")?.use { it.statSize }
    } catch (e: Exception) {
        null
    }

    private fun assetLength(uri: Uri): Long? = try {
        cr.openAssetFileDescriptor(uri, "r")?.use { it.length }?.takeIf { it >= 0 }
    } catch (e: Exception) {
        null
    }

    private fun isMedia(uri: Uri) = uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority == MediaStore.AUTHORITY

    private fun Cursor.str(i: Int): String? = if (i < 0 || isNull(i)) null else getString(i)
    private fun Cursor.long(i: Int): Long? = if (i < 0 || isNull(i)) null else getLong(i)

    companion object {
        const val SHARE_CACHE = "share"
        /** `MediaStore.MediaColumns.DATE_TAKEN` (the column exists on images/videos since API 1; the constant is 29+). */
        private const val DATE_TAKEN = "datetaken"
    }
}
