package app.ferry.share

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsFile
import app.ferry.core.fs.FsKind
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.FsRoot
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.FsSource
import app.ferry.media.ContentRangeSource
import app.ferry.media.MediaRepo
import app.ferry.ui.common.MediaAccess
import app.ferry.ui.common.PermissionPlanner
import app.ferry.ui.common.mediaAccess
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException

/**
 * 2.3 (design §3.3): the phone's photos and videos for other devices: "All", then the albums, newest first whatever order is
 * asked for (B530). Read only.
 *
 * Names aren't unique here, so every entry has a key: `all`, `b<album>`, `i<photo>`, `v<video>`. **A key opens only what the
 * list shows** (rule 0, clause 10): it is looked up with the list's own query, so a photo in the trash, one that is still
 * arriving or an id of another kind of file is `not_found`; no address is ever built from a key alone.
 * Files are read with their location inside (`setRequireOriginal`); without that permission [note] says `no_location`, and the
 * hash is of the same bytes that are sent.
 */
class PhotosSource(
    private val ctx: Context,
    private val cr: ContentResolver = ctx.contentResolver,
    private val allowed: () -> MediaAccess = { mediaAccess(ctx) },
    /** "All files access": with it Android leaves out no photo, whatever was chosen. */
    private val seesAll: () -> Boolean = { Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager() },
) : FsSource {
    /**
     * CO303: "selected photos" is kept only as long as Android leaves out the others. With "All files access" the list would hold
     * every photo and nothing says which ones were chosen: then others see none.
     */
    private fun access(): MediaAccess = allowed().let { if (it == MediaAccess.Partial && seesAll()) MediaAccess.None else it }

    override val root = FsRoot("photos", "Photos and videos")

    private fun mayLocate(): Boolean = Build.VERSION.SDK_INT < 29 ||
        ctx.checkSelfPermission(PermissionPlanner.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Plan §2.1: the first of this order that applies. */
    fun note(): String? = when (access()) {
        MediaAccess.None -> "no_access"
        MediaAccess.Partial -> "partial"
        MediaAccess.Full -> if (mayLocate()) null else "no_location"
    }

    override fun list(parts: List<String>, sort: FsSort, offset: Int, limit: Int): FsListing {
        val note = note()
        if (parts.size > 1) throw notFound() // a photo isn't a folder
        if (access() == MediaAccess.None) return FsListing(listOf(root.label), emptyList(), 0, note)
        if (parts.isEmpty()) {
            val all = albums()
            return FsListing(listOf(root.label), all.drop(offset).take(limit), all.size, note)
        }
        val album = album(parts[0])
        query(album, null)?.use { c ->
            val total = c.count
            if (total == 0 && album != null) throw notFound()
            val title = if (album == null) ALL else if (c.moveToFirst()) c.text(BUCKET_NAME) ?: NO_NAME else NO_NAME
            val out = ArrayList<FsEntry>(minOf(limit, maxOf(0, total - offset)))
            if (c.moveToPosition(offset)) do out += c.entry() while (out.size < limit && c.moveToNext())
            return FsListing(listOf(root.label, title), out, total, note)
        }
        throw notFound()
    }

    override fun open(parts: List<String>): FsFile {
        val r = find(parts)
        val uri = if (Build.VERSION.SDK_INT >= 29 && mayLocate()) MediaStore.setRequireOriginal(r.uri) else r.uri
        // Only really opening it tells whether it can be read, and how long it is (MediaStore may not know yet).
        val size = cr.openFileDescriptor(uri, "r")?.use { it.statSize } ?: throw FileNotFoundException(r.key)
        if (size < 0) throw FileNotFoundException(r.key)
        return FsFile(r.entry.name, size, r.entry.mtimeMs * 1_000_000, r.key, ContentRangeSource(cr, uri, size, "$size-${r.entry.mtimeMs}"))
    }

    override fun thumb(parts: List<String>, size: Int): ByteArray? {
        val r = find(parts)
        val b: Bitmap? = if (Build.VERSION.SDK_INT >= 29) {
            cr.loadThumbnail(r.uri, Size(size, size), null)
        } else {
            val id = ContentUris.parseId(r.uri)
            @Suppress("DEPRECATION")
            if (r.entry.kind == FsKind.VIDEO) MediaStore.Video.Thumbnails.getThumbnail(cr, id, MediaStore.Video.Thumbnails.MINI_KIND, null)
            else MediaStore.Images.Thumbnails.getThumbnail(cr, id, MediaStore.Images.Thumbnails.MINI_KIND, null)
        }
        if (b == null) return null
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private class Row(val key: String, val uri: Uri, val entry: FsEntry)

    /** The place of one photo: its album (or `all`) and its key. */
    private fun find(parts: List<String>): Row {
        if (parts.size != 2) throw notFound()
        if (access() == MediaAccess.None) throw FsRefused(403, "no_access")
        val album = album(parts[0])
        if (!ITEM.matches(parts[1])) throw notFound()
        return query(album, parts[1])?.use { c ->
            if (!c.moveToFirst()) null
            else Row(parts[1], ContentUris.withAppendedId(MediaRepo.collection(parts[1][0] == 'v'), c.getLong(0)), c.entry())
        } ?: throw notFound()
    }

    /** null = all. */
    private fun album(key: String): String? = when {
        key == ALL_KEY -> null
        ALBUM.matches(key) -> key.substring(1)
        else -> throw notFound()
    }

    /**
     * The one query, for the list and for a single key. The files table holds photos and videos together, so pages and the
     * total need no merging. Android leaves out what is in the trash or still arriving (from 10 on), and what this app may
     * not see (selected photos only).
     */
    private fun query(album: String?, item: String?): Cursor? {
        val where = StringBuilder("media_type IN (1,3)")
        val args = ArrayList<String>()
        if (album != null) {
            where.append(" AND bucket_id = ?")
            args += album
        }
        if (item != null) {
            where.append(" AND media_type = ? AND _id = ?")
            args += if (item[0] == 'v') "3" else "1"
            args += item.substring(1)
        }
        return cr.query(MediaStore.Files.getContentUri("external"), COLUMNS, where.toString(), args.toTypedArray(), "date_modified DESC, _id DESC")
    }

    private fun albums(): List<FsEntry> {
        val found = LinkedHashMap<String, FsEntry>()
        var newest = 0L
        query(null, null)?.use { c ->
            while (c.moveToNext()) {
                val ms = c.date()
                if (newest == 0L) newest = ms
                val id = c.text(BUCKET) ?: continue
                if (id !in found) found[id] = FsEntry(c.text(BUCKET_NAME) ?: NO_NAME, FsKind.FOLDER, 0, ms, key = "b$id")
            }
        }
        return listOf(FsEntry(ALL, FsKind.FOLDER, 0, newest, key = ALL_KEY)) + found.values
    }

    private fun Cursor.text(i: Int): String? = if (isNull(i)) null else getString(i)
    private fun Cursor.date(): Long = if (isNull(DATE)) 0 else getLong(DATE) * 1000

    private fun Cursor.entry(): FsEntry {
        val video = getInt(TYPE) == 3
        return FsEntry(text(NAME) ?: "file", if (video) FsKind.VIDEO else FsKind.PHOTO, if (isNull(SIZE)) 0 else getLong(SIZE), date(),
            thumb = true, key = (if (video) "v" else "i") + getLong(0))
    }

    private companion object {
        const val ALL = "All"
        const val ALL_KEY = "all"
        /** Photos directly on the storage have no album name on some phones. */
        const val NO_NAME = "Other"
        val ALBUM = Regex("b-?[0-9]{1,19}")
        val ITEM = Regex("[iv][0-9]{1,18}") // not \\d: Android takes the digits of every script for it
        val COLUMNS = arrayOf("_id", "media_type", "_display_name", "_size", "date_modified", "bucket_id", "bucket_display_name")
        const val TYPE = 1
        const val NAME = 2
        const val SIZE = 3
        const val DATE = 4
        const val BUCKET = 5
        const val BUCKET_NAME = 6

        fun notFound() = FsRefused(404, "not_found")
    }
}
