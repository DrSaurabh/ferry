package app.ferry.share

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import app.ferry.core.files.FileTypes
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsFile
import app.ferry.core.fs.FsKind
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.FsSource
import app.ferry.media.ContentRangeSource
import app.ferry.media.MediaRepo
import java.io.FileNotFoundException

/**
 * 2.3 (design §3.3): the `Download` folder on Android 10, where files can't be listed by path (proof 4): what MediaStore
 * shows Ferry there, photos, videos and Ferry's own files. The folders are made from the rows' own paths. Read only, and a
 * place opens only what the list shows: both ask with the same query, which leaves out what is still arriving.
 */
@RequiresApi(29)
class DownloadsMediaSource(
    ctx: Context,
    private val note: () -> String?,
    /** May photos be read with their location ([DownloadsAccess.mayLocate])? */
    private val mayLocate: () -> Boolean,
    private val cr: ContentResolver = ctx.contentResolver,
) : FsSource {
    override val root = DownloadsSource.ROOT

    override fun list(parts: List<String>, sort: FsSort, offset: Int, limit: Int): FsListing {
        val folders = LinkedHashMap<String, Long>() // name → newest date in it
        val files = ArrayList<FsEntry>()
        for (r in rows(parts)) {
            val below = r.folder.drop(parts.size)
            if (below.isEmpty()) files += FsEntry(r.name, FileTypes.kind(r.name), r.size, r.ms)
            else folders[below[0]] = maxOf(folders[below[0]] ?: 0, r.ms)
        }
        if (parts.isNotEmpty() && files.isEmpty() && folders.isEmpty()) throw notFound()
        val all = (folders.map { (n, ms) -> FsEntry(n, FsKind.FOLDER, 0, ms) } + files)
            .sortedWith(DownloadsSource.order(sort, { it.isFolder }, { it.name }, { it.mtimeMs }))
        return FsListing(listOf(root.label) + parts, all.drop(offset).take(limit), all.size, note())
    }

    override fun open(parts: List<String>): FsFile {
        if (parts.isEmpty()) throw notFound()
        val r = rows(parts.dropLast(1)).firstOrNull { it.folder.size == parts.size - 1 && it.name == parts.last() } ?: throw notFound()
        val uri = if (r.media && mayLocate()) MediaStore.setRequireOriginal(r.uri) else r.uri
        val size = cr.openFileDescriptor(uri, "r")?.use { it.statSize } ?: throw FileNotFoundException("no file")
        if (size < 0) throw FileNotFoundException("no size")
        return FsFile(r.name, size, r.ms * 1_000_000, "${r.uri}", ContentRangeSource(cr, uri, size, "$size-${r.ms}"))
    }

    /** [folder] = below `Download`. */
    private class Row(val uri: Uri, val media: Boolean, val name: String, val folder: List<String>, val size: Long, val ms: Long)

    /** Every file in the folder [parts] and below it that Android shows Ferry; nothing hidden on the way. */
    private fun rows(parts: List<String>): List<Row> {
        val top = (listOf(FOLDER) + parts).joinToString("/") + "/"
        val out = ArrayList<Row>()
        // substr instead of LIKE: % and _ may stand in a folder's name
        cr.query(MediaStore.Files.getContentUri("external"), COLUMNS, "substr(relative_path, 1, ${letters(top)}) = ? AND mime_type IS NOT NULL",
            arrayOf(top), null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val folder = c.getString(2).trimEnd('/').split('/').drop(1)
                if (name.startsWith(".") || folder.any { it.startsWith(".") }) continue
                val type = c.getInt(5)
                val id = c.getLong(0)
                val uri = ContentUris.withAppendedId(if (type == PHOTO || type == VIDEO) MediaRepo.collection(type == VIDEO) else MediaStore.Files.getContentUri("external"), id)
                out += Row(uri, type == PHOTO || type == VIDEO, name, folder, if (c.isNull(3)) 0 else c.getLong(3), (if (c.isNull(4)) 0 else c.getLong(4)) * 1000)
            }
        }
        return out
    }

    internal companion object {
        /** As SQLite counts: an emoji is one letter there and two in Kotlin (CS303). */
        fun letters(s: String): Int = s.codePointCount(0, s.length)

        const val FOLDER = "Download"
        const val PHOTO = 1
        const val VIDEO = 3
        val COLUMNS = arrayOf("_id", "_display_name", "relative_path", "_size", "date_modified", "media_type")
        fun notFound() = FsRefused(404, "not_found")
    }
}
