package app.ferry.delete

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import androidx.annotation.RequiresApi
import app.ferry.AppGraph
import app.ferry.ui.common.MediaAccess
import app.ferry.ui.common.mediaAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * 2.3 Ph52 (rule 0, clause 7): this phone's gallery for [DeleteFlow]. **The only file of Ferry that may name `createTrashRequest`**
 * (`DeleteOnlyHereTest`), and even here nothing is deleted: Android shows its own question and moves the photos itself after a yes.
 * Everything else only reads. Ferry doesn't have, and never asks for, the permission that would leave the question out.
 */
@RequiresApi(DeleteRule.FIRST_SDK)
class DeleteOriginals(private val ctx: Context) : PhonePhotos {
    private val cr: ContentResolver get() = ctx.contentResolver

    override val countable: Boolean get() = mediaAccess(ctx) == MediaAccess.Full

    /** The original, for reading; null if Android would only give a copy without its location, or nothing. */
    private fun open(uri: String): ParcelFileDescriptor? = try {
        cr.openFileDescriptor(MediaStore.setRequireOriginal(Uri.parse(uri)), "r")
    } catch (e: Exception) {
        null
    }

    override fun stamp(uri: String): Stamp? {
        val row = try {
            cr.query(Uri.parse(uri), ROW, Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_EXCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
            }, null)?.use { c ->
                if (!c.moveToFirst() || c.getInt(3) != 0 || c.getInt(4) != 0) null
                else Stamp(if (c.isNull(0)) -1 else c.getLong(0), c.getLong(1), c.getLong(2), -1, 0)
            }
        } catch (e: Exception) {
            AppGraph.log("delete", "row: ${e.javaClass.simpleName}")
            null
        } ?: return null
        return try {
            open(uri)?.use { fd -> Os.fstat(fd.fileDescriptor).let { row.copy(fileSize = it.st_size, fileModifiedNs = it.st_mtim.tv_sec * 1_000_000_000 + it.st_mtim.tv_nsec) } }
        } catch (e: Exception) {
            null
        } ?: row
    }

    override suspend fun sum(uri: String): Sum? = withContext(Dispatchers.IO) {
        try {
            val fd = open(uri) ?: return@withContext null
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { s ->
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(1 shl 18)
                var n = 0L
                while (true) {
                    ensureActive()
                    val r = s.read(buf)
                    if (r < 0) break
                    md.update(buf, 0, r)
                    n += r
                }
                Sum(md.digest().joinToString("") { "%02x".format(it) }, n)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppGraph.log("delete", "read: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Android's question as something the screen can start. */
    override fun question(uris: List<String>, trash: Boolean): Any? =
        MediaStore.createTrashRequest(cr, uris.map(Uri::parse), trash).intentSender

    override fun trashed(uris: List<String>): Set<String> {
        val byId = uris.associateBy { it.substringAfterLast('/') }
        val out = HashSet<String>()
        for (ids in byId.keys.chunked(500)) for (all in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            try {
                cr.query(all, arrayOf(MediaStore.MediaColumns._ID), Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns._ID} IN (${ids.joinToString(",") { it.toLong().toString() }})")
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
                }, null)?.use { c -> while (c.moveToNext()) byId[c.getString(0)]?.let(out::add) }
            } catch (e: Exception) {
                AppGraph.log("delete", "count: ${e.javaClass.simpleName}")
            }
        }
        return out
    }

    private companion object {
        val ROW = arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.IS_TRASHED, MediaStore.MediaColumns.IS_PENDING)
    }
}

/** Below Android 11: no gallery to ask, no button ([DeleteRule.mayOffer]). */
object NoDeleting : PhonePhotos {
    override fun stamp(uri: String): Stamp? = null
    override suspend fun sum(uri: String): Sum? = null
    override fun question(uris: List<String>, trash: Boolean): Any? = null
    override fun trashed(uris: List<String>): Set<String> = emptySet()
    override val countable = true
}
