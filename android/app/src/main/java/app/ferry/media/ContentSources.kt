package app.ferry.media

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import app.ferry.AppGraph
import app.ferry.core.cast.CastFile
import app.ferry.core.http.RangeSource
import app.ferry.core.net.FerryException
import app.ferry.core.upload.OpenedSource
import app.ferry.core.upload.SourceMeta
import app.ferry.core.upload.UploadSource
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * `UploadSource` over a content (or file) URI (plan §4.7). With [requireOriginal] the URI is opened through
 * `MediaStore.setRequireOriginal` only; a failure is `OriginalUnreadable` and there is **no fallback** to the plain,
 * redacted stream [PB5] [H19]. [refreshMeta] re-reads size and date after "file changed" [B5].
 */
class ContentUploadSource(
    private val cr: ContentResolver,
    private val uri: Uri,
    private val requireOriginal: Boolean,
    override val displayName: String,
    private val refreshMeta: () -> SourceMeta,
) : UploadSource {
    override fun open(): OpenedSource {
        val target = if (requireOriginal && Build.VERSION.SDK_INT >= 29) MediaStore.setRequireOriginal(uri) else uri
        val pfd = try {
            cr.openFileDescriptor(target, "r")
        } catch (e: Exception) {
            throw if (requireOriginal) FerryException.OriginalUnreadable(e) else FerryException.SourceUnreadable(e)
        } ?: throw if (requireOriginal) FerryException.OriginalUnreadable(null) else FerryException.SourceUnreadable(null)
        val len = pfd.statSize
        val input = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        return object : OpenedSource {
            override val length: Long = if (len >= 0) len else -1
            override val stream: InputStream = input
            override fun close() = input.close()
        }
    }

    override fun refresh(): SourceMeta = refreshMeta()
}

/** A share URI that could not be read while preparing: the engine marks it "Can't read this file any more". */
class UnreadableSource(override val displayName: String) : UploadSource {
    override fun open(): OpenedSource = throw FerryException.SourceUnreadable(null)
    override fun refresh(): SourceMeta = throw FerryException.SourceUnreadable(null)
}

/**
 * The phone's media for a cast (design §6): a [RangeSource] over a MediaStore URI. Each request opens the file and
 * **positions the channel** at the range start, so a seek on the TV costs nothing; the stream closes the descriptor.
 * [etag] = size-date, so the TV's `If-Range` notices a file that changed.
 */
class ContentRangeSource(
    private val cr: ContentResolver,
    private val uri: Uri,
    override val length: Long,
    override val etag: String,
) : RangeSource {
    override fun openAt(offset: Long): InputStream {
        val pfd = cr.openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())
        val input = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        if (offset > 0) {
            try {
                input.channel.position(offset)
            } catch (e: IOException) { // not a seekable file (unusual provider): skip instead
                var left = offset
                while (left > 0) {
                    val n = input.skip(left)
                    if (n <= 0) {
                        input.close()
                        throw IOException("can't reach byte $offset of $uri")
                    }
                    left -= n
                }
            }
        }
        return input
    }
}

/** Picker items → the files a cast serves (name, MIME type and size from MediaStore; the size from the file itself). */
object CastFiles {
    fun build(cr: ContentResolver, picks: List<MediaPick>): List<CastFile> = picks.mapNotNull { p ->
        val base = if (p.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ContentUris.withAppendedId(base, p.id)
        try {
            var name = "item-${p.id}"
            var mime = if (p.isVideo) "video/mp4" else "image/jpeg"
            var size = -1L
            var date = 0L
            var taken: Long? = null
            cr.query(
                uri,
                // CO10 (Ph28b): DATE_TAKEN (ms) for the TV's date line; "datetaken" on every API level.
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Images.ImageColumns.DATE_TAKEN),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    c.getString(1)?.takeIf { it.contains('/') }?.let { mime = it }
                    if (!c.isNull(2)) size = c.getLong(2)
                    if (!c.isNull(3)) date = c.getLong(3)
                    if (!c.isNull(4)) taken = c.getLong(4).takeIf { it > 0 }
                }
            }
            cr.openFileDescriptor(uri, "r")?.use { if (it.statSize >= 0) size = it.statSize }
            if (size < 0) null else CastFile(name, mime, ContentRangeSource(cr, uri, size, "$size-$date"), taken)
        } catch (e: Exception) { // gone or unreadable: left out of the cast
            AppGraph.log("cast", "can't offer ${p.id}: $e")
            null
        }
    }

    /**
     * Ph18 (CP140, E7, PO7): one document from `ACTION_OPEN_DOCUMENT` (PDF or text) for a cast `kind:document`: name and
     * size from `OpenableColumns` (not MediaStore), bytes through the same content range source. null if unreadable.
     */
    /** Documents up to this size are hashed before the cast (on the caller's IO thread). */
    private const val HASH_MAX = 200L * 1024 * 1024

    private fun sha256(src: ContentRangeSource): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        src.openAt(0).use { i ->
            val b = ByteArray(64 * 1024)
            while (true) {
                val n = i.read(b)
                if (n < 0) break
                md.update(b, 0, n)
            }
        }
        return app.ferry.core.util.Hex.encode(md.digest())
    }

    /**
     * Ph32 (M2, not wired yet): one file the TV keeps (`kind:"copy"`, APK/PDF/EPUB from the system file chooser). Always
     * hashed (≤ 2 GB, [app.ferry.core.cast.ReceivedFiles.MAX_BYTES]): the TV keeps a copy only with the phone's hash
     * (B386). null if unreadable or too big. Call on an IO thread.
     */
    fun copy(cr: ContentResolver, uri: android.net.Uri): CastFile? = try {
        var name = "file"
        var size = -1L
        cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        cr.openFileDescriptor(uri, "r")?.use { if (it.statSize >= 0) size = it.statSize }
        val mime = cr.getType(uri)?.takeIf { it.contains('/') } ?: "application/octet-stream"
        if (size < 0 || size > app.ferry.core.cast.ReceivedFiles.MAX_BYTES) {
            null
        } else {
            val src = ContentRangeSource(cr, uri, size, "$size-copy")
            CastFile(name, mime, src, sha256 = sha256(src))
        }
    } catch (e: Exception) {
        AppGraph.log("cast", "can't offer the copy $uri: $e")
        null
    }

    /**
     * 2.3 Ph50: a file prepared for sending (location question answered) for a TV that still has 2.2; hashed right before its
     * own copy ([CastFile.checked]). null if unreadable or too big.
     */
    fun copy(cr: ContentResolver, p: PreparedItem): CastFile? {
        if (p.unreadable) return null
        return try {
            val uri = if (p.requireOriginal && Build.VERSION.SDK_INT >= 29) MediaStore.setRequireOriginal(p.uri) else p.uri
            val size = cr.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
            if (size < 0 || size > app.ferry.core.cast.ReceivedFiles.MAX_BYTES) return null
            val src = ContentRangeSource(cr, uri, size, "$size-copy")
            val mime = cr.getType(p.uri)?.takeIf { it.contains('/') } ?: "application/octet-stream"
            CastFile(p.name, mime, src, hash = {
                try {
                    sha256(src)
                } catch (e: IOException) {
                    AppGraph.log("cast", "can't read the file to copy: $e")
                    null
                }
            })
        } catch (e: Exception) {
            AppGraph.log("cast", "can't offer the copy: $e")
            null
        }
    }

    fun document(cr: ContentResolver, uri: android.net.Uri): CastFile? = try {
        var name = "document"
        var size = -1L
        cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        cr.openFileDescriptor(uri, "r")?.use { if (it.statSize >= 0) size = it.statSize }
        val mime = cr.getType(uri)?.takeIf { it.contains('/') }
            ?: if (name.endsWith(".pdf", ignoreCase = true)) "application/pdf" else "text/plain"
        if (size < 0) {
            null
        } else {
            val src = ContentRangeSource(cr, uri, size, "$size-doc")
            // Ph32 (S2, B386): the TV checks a document/book against this hash (`X-Ferry-Sha256`).
            val hex = if (size <= HASH_MAX) sha256(src) else null
            CastFile(name, mime, src, sha256 = hex)
        }
    } catch (e: Exception) {
        AppGraph.log("cast", "can't offer the document $uri: $e")
        null
    }
}
