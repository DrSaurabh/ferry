package app.ferry.media

import android.content.Context
import android.media.MediaScannerConnection
import app.ferry.AppGraph
import app.ferry.core.download.DownloadSink
import app.ferry.core.files.FreeNames
import app.ferry.core.fs.Placed
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A [DownloadSink] into the phone's public folders that also says what became of the file (2.3, design §3.2). */
interface PlacingSink : DownloadSink {
    /**
     * After the stream is closed: gives the file its place, never on top of another one. With [sha256] (hex of its bytes) a
     * file with the same content is enough: result `skipped`, nothing new is kept.
     */
    fun place(sha256: String?): Placed

    /** False when the file couldn't get its date (H240). */
    val dateKept: Boolean

    /** Save to phone: always a new file, as in 2.2. */
    override fun commit(): String = place(null).name
}

/**
 * 2.3 (design §3.2), Android 7.1 to 9: saving into a public folder without MediaStore's help.
 * 1. The bytes go into a file with a unique name in Ferry's own folder on the same storage, so nobody ever sees half a file;
 *    the date is set there, because Android 7 refuses it in public folders (proof 2).
 * 2. Under one lock: `createNewFile` takes the first free name, which fails if anything has that name; then the finished file
 *    is renamed onto this own empty one. A file of anybody else is never replaced or deleted.
 * 3. Before a name is taken it is noted beside the unique file. After a crash [cleanup] removes that name only if the file is
 *    still empty; one with content is never touched.
 */
class PublicFileSink(
    private val ctx: Context,
    private val name: String,
    private val place: DownloadSinks.Place,
    private val mtimeMs: Long?,
) : PlacingSink {
    private val temp = File(ownFolder(ctx), UUID.randomUUID().toString() + PART)
    private val note = File(temp.path + NOTE)
    private var saved: File? = null
    private val scanned = CountDownLatch(1)
    @Volatile private var uri = ""

    override var dateKept = true
        private set

    override fun open(): OutputStream {
        val folder = temp.parentFile!!
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for arriving files")
        val out = FileOutputStream(temp)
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

    override fun place(sha256: String?): Placed {
        val result = synchronized(DownloadSinks.placing) { takeName(sha256) }
        val f = checkNotNull(saved)
        MediaScannerConnection.scanFile(ctx, arrayOf(f.path), arrayOf(DownloadSinks.mimeFor(f.name))) { _, u -> // into the gallery
            uri = u?.toString().orEmpty()
            scanned.countDown()
        }
        return result
    }

    private fun takeName(sha256: String?): Placed {
        if (mtimeMs != null) dateKept = temp.setLastModified(mtimeMs) && temp.lastModified() / 1000 == mtimeMs / 1000
        val folder = place.folder()
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("${place.relativePath} can't be made")
        var i = 0
        while (true) {
            val n = FreeNames.numbered(name, i++)
            val target = File(folder, n)
            if (target.exists()) {
                if (sha256 != null && target.isFile && target.length() == temp.length() && hashOf(target) == sha256) {
                    abort()
                    saved = target
                    return Placed("skipped", n, true)
                }
                continue
            }
            note.writeText(target.path)
            if (!target.createNewFile()) continue // somebody was faster
            if (!temp.renameTo(target)) {
                if (target.length() == 0L) target.delete()
                throw IOException("can't be moved to ${place.relativePath}")
            }
            note.delete()
            saved = target
            return Placed(if (n == name) "saved" else "renamed", n, dateKept)
        }
    }

    private fun hashOf(f: File): String? = try {
        f.inputStream().use { FreeNames.sha256(it) }
    } catch (e: IOException) {
        null
    }

    override fun abort() {
        temp.delete()
        note.delete()
    }

    /** "Open" needs the content address from the gallery. */
    override fun openUri(): String {
        if (saved != null && !scanned.await(10, TimeUnit.SECONDS)) AppGraph.log("download", "the gallery hasn't taken the file after 10 s")
        return uri
    }

    companion object {
        private const val PART = ".part"
        private const val NOTE = ".place"

        private fun ownFolder(ctx: Context): File =
            File(ctx.getExternalFilesDir(null) ?: throw IOException("the shared storage isn't there"), "arriving")

        /** At process start, before anything arrives: what a crash left. Returns how many unfinished files went. */
        fun cleanup(ctx: Context): Int {
            val left = try {
                ownFolder(ctx).listFiles().orEmpty()
            } catch (e: IOException) {
                return 0
            }
            for (n in left.filter { it.name.endsWith(NOTE) }) {
                val taken = File(n.readText())
                val ours = DownloadSinks.Place.values().any { it.folder() == taken.parentFile }
                if (ours && taken.isFile && taken.length() == 0L) taken.delete()
                n.delete()
            }
            return left.filter { it.name.endsWith(PART) }.count { it.delete() }
        }
    }
}
