package app.ferry.core.cast

import app.ferry.core.files.FileTypes
import app.ferry.core.files.FreeNames
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsFile
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.FsRoot
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.FsSource
import app.ferry.core.fs.Incoming
import app.ferry.core.fs.IncomingFile
import app.ferry.core.fs.Placed
import app.ferry.core.fs.UploadReceiver
import app.ferry.core.http.RangeSource
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * 2.3 Ph53 (design §4.1, B8): **Copied to this TV** = `files/received/`, the one place of a TV that other devices can look into and
 * send to. [FsRoutes][app.ferry.core.fs.FsRoutes] uses it for both.
 *
 * - Looking (rule 0, clause 11): one flat list of what [ReceivedFiles.list] shows; a name that isn't in it is nowhere.
 * - Receiving (clauses 1, 4, 5): into a part file of its own; only with the right checksum, and under the lock that 2.2's copy
 *   uses, too, it gets a free name. Nothing is replaced; the same content once more is `skipped`.
 * - Limits of 2.2: 2 GB a file, [ReceivedFiles.SPARE_BYTES] stay free.
 */
class ReceivedPlace(
    private val dir: File,
    private val free: () -> Long = { dir.apply { mkdirs() }.usableSpace },
    /** A small picture of a photo or video, or null. */
    private val picture: (File, Int) -> ByteArray? = { _, _ -> null },
    /** A new file has its place (not for `skipped`); on the server's thread. */
    private val onPlaced: (IncomingFile, File) -> Unit = { _, _ -> },
) : FsSource, UploadReceiver {
    override val root = ROOT

    // ------------------------------------------------------------------ looking

    override fun list(parts: List<String>, sort: FsSort, offset: Int, limit: Int): FsListing {
        if (parts.isNotEmpty()) throw notFound() // no folders here
        val byName = compareBy<ReceivedFiles.Entry>({ it.file.name.lowercase() }, { it.file.name })
        val all = files().sortedWith(if (sort == FsSort.Name) byName else compareByDescending<ReceivedFiles.Entry> { it.mtimeMs }.then(byName))
        val page = all.drop(offset).take(limit).map { FsEntry(it.file.name, FileTypes.kind(it.file.name), it.size, it.mtimeMs) }
        return FsListing(listOf(root.label), page, all.size)
    }

    override fun open(parts: List<String>): FsFile {
        val f = find(parts)
        val size = FileInputStream(f).use { it.channel.size() }
        val ms = f.lastModified()
        return FsFile(f.name, size, ms * 1_000_000, f.name, ReadOnly(f, size, "$size-$ms"))
    }

    override fun thumb(parts: List<String>, size: Int): ByteArray? = picture(find(parts), size)

    private fun files() = ReceivedFiles.list(dir).filter { it.file.canonicalPath == File(dir.canonicalFile, it.file.name).path } // no links

    private fun find(parts: List<String>): File = files().firstOrNull { parts.size == 1 && it.file.name == parts[0] }?.file ?: throw notFound()

    private class ReadOnly(private val f: File, override val length: Long, override val etag: String) : RangeSource {
        override fun openAt(offset: Long): InputStream = FileInputStream(f).also { it.channel.position(offset) }
    }

    // ------------------------------------------------------------------ receiving

    override fun check(m: IncomingFile): FsRefused? = when {
        m.size > ReceivedFiles.MAX_BYTES -> FsRefused(413, "too_big")
        m.size + ReceivedFiles.SPARE_BYTES > free() -> FsRefused(507, "disk_full")
        else -> null
    }

    override fun begin(m: IncomingFile): Incoming {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("no folder")
        return Arriving(m, File(dir, "$PART${System.nanoTime()}-${numbers.incrementAndGet()}.part"))
    }

    private inner class Arriving(private val m: IncomingFile, private val part: File) : Incoming {
        private val out = FileOutputStream(part)

        override fun write(b: ByteArray, n: Int) = out.write(b, 0, n)

        override fun commit(sha256: String): Placed {
            out.fd.sync()
            out.close()
            // on the part file, so nobody ever sees it with another date; read back, some storages only say yes
            val want = m.mtimeMs?.takeIf { it > 0 }
            val kept = want == null || part.setLastModified(want) && Math.abs(part.lastModified() - want) <= 2_000
            val (placed, file) = synchronized(ReceivedFiles) {
                val there = ReceivedFiles.list(dir).filter { it.size == part.length() && FreeNames.madeFrom(m.name, it.file.name) }
                    .firstOrNull { FreeNames.sha256(it.file.inputStream()) == sha256 }
                if (there != null) {
                    part.delete()
                    return Placed("skipped", there.file.name, kept)
                }
                var n = 0
                while (File(dir, FreeNames.numbered(m.name, n)).exists()) n++
                val dest = File(dir, FreeNames.numbered(m.name, n))
                if (!part.renameTo(dest)) throw IOException("rename")
                Placed(if (n == 0) "saved" else "renamed", dest.name, kept) to dest
            }
            try {
                onPlaced(m, file)
            } catch (e: Exception) {
                // the file is safe; only the screen doesn't know it yet
            }
            return placed
        }

        override fun abort() {
            try {
                out.close()
            } catch (e: IOException) {
                // it goes anyway
            }
            part.delete()
        }
    }

    companion object {
        val ROOT = FsRoot("received", "Copied to this TV")

        /** As 2.2's copies: what an ended process left behind goes at the start (`StaleFiles.deleteParts`). */
        const val PART = ".copy-"
        private val numbers = AtomicLong()

        private fun notFound() = FsRefused(404, "not_found")
    }
}
