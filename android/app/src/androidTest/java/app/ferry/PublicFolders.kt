package app.ferry

import android.content.ContentUris
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import app.ferry.media.DownloadSinks.Place
import app.ferry.probe.Probe
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 2.3 Ph46: what lies in Ferry's public folders, the unfinished ones included; by MediaStore, up to Android 9 by path. */
object PublicFolders {
    class Entry(val name: String, val uri: Uri?, val file: File?, val pending: Boolean, val dateS: Long) {
        fun bytes(): ByteArray = file?.readBytes() ?: Probe.context.contentResolver.openInputStream(uri!!)!!.use { it.readBytes() }
        /**
         * Up to Android 9 with its row in the gallery: a list with rows of files that are gone isn't what a phone has. Ferry's own
         * scan of a file that has just arrived may still be waiting and would add the row afterwards; Android scans one after the
         * other, so when ours is through, Ferry's is, too.
         */
        fun delete() {
            val cr = Probe.context.contentResolver
            if (file != null) {
                val through = CountDownLatch(1)
                MediaScannerConnection.scanFile(Probe.context, arrayOf(file.path), null) { _, _ -> through.countDown() }
                if (!through.await(10, TimeUnit.SECONDS)) Probe.record("scan_wait", "no answer for ${file.name}")
            }
            runCatching { if (file != null) cr.delete(MediaStore.Files.getContentUri("external"), "_data = ?", arrayOf(file.path)) else cr.delete(uri!!, null, null) }
            runCatching { file?.delete() }
        }
    }

    fun list(p: Place): List<Entry> {
        if (Build.VERSION.SDK_INT < 29) return p.folder().listFiles().orEmpty().map { Entry(it.name, null, it, false, it.lastModified() / 1000) }
        val sel = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("${p.relativePath}/%")
        val cols = arrayOf("_id", "_display_name", "is_pending", "date_modified")
        val cr = Probe.context.contentResolver
        val c = if (Build.VERSION.SDK_INT >= 30) cr.query(p.collection(), cols, Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, sel)
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }, null) else @Suppress("DEPRECATION") cr.query(MediaStore.setIncludePending(p.collection()), cols, sel, args, null)
        val out = mutableListOf<Entry>()
        c?.use { while (it.moveToNext()) out += Entry(it.getString(1), ContentUris.withAppendedId(p.collection(), it.getLong(0)), null, it.getInt(2) == 1, it.getLong(3)) }
        return out
    }

    /** Up to Android 9: files that are still on their way, in Ferry's own folder. */
    fun arriving(): List<String> = File(Probe.context.getExternalFilesDir(null), "arriving").list().orEmpty().toList()
}
