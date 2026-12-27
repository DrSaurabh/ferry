package app.ferry.share

import app.ferry.core.files.FileTypes
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsFile
import app.ferry.core.fs.FsKind
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.FsRoot
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.FsSource
import app.ferry.core.http.RangeSource
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * 2.3 (design §3.3): the phone's `Download` folder [dir] with its subfolders for other devices, by path (Android 7.1 to 9,
 * and from 11 on; Android 10 can't list it: [DownloadsMediaSource]).
 *
 * **Strictly read only (rule 0, clause 6).** The permission behind it could change every file, so this class can only list,
 * measure and open for reading; `DownloadsSourceReadOnlyTest` knows every call it makes and refuses any other.
 *
 * A place is the names from [dir] down, and **each name must stand in the list of its folder** (clause 10): hidden names,
 * links and whatever Android doesn't show Ferry are nowhere, in the list and again when opening. If a file can be read is
 * found out by opening it, never by asking whether it exists (Android says yes for files it won't open, proof 4).
 */
class DownloadsSource(private val dir: File, private val note: () -> String? = { null }) : FsSource {
    override val root = ROOT

    override fun list(parts: List<String>, sort: FsSort, offset: Int, limit: Int): FsListing {
        val why = note()
        if (why == "no_access") return FsListing(listOf(root.label), emptyList(), 0, why)
        val folder = find(parts)
        if (!folder.isDirectory) throw notFound()
        val all = names(folder).map { File(folder, it) }.filter { !it.isLink() }
            .map { Row(it, it.isDirectory, it.lastModified()) }.sortedWith(order(sort, { it.folder }, { it.file.name }, { it.ms }))
        val page = all.drop(offset).take(limit).map {
            if (it.folder) FsEntry(it.file.name, FsKind.FOLDER, 0, it.ms) else FsEntry(it.file.name, FileTypes.kind(it.file.name), it.file.length(), it.ms)
        }
        return FsListing(listOf(root.label) + parts, page, all.size, why)
    }

    override fun open(parts: List<String>): FsFile {
        if (note() == "no_access") throw FsRefused(403, "no_access")
        val f = find(parts)
        if (f.isDirectory) throw notFound()
        val size = FileInputStream(f).use { it.channel.size() }
        val ms = f.lastModified()
        return FsFile(f.name, size, ms * 1_000_000, f.path, ReadOnly(f, size, "$size-$ms"))
    }

    private class Row(val file: File, val folder: Boolean, val ms: Long)

    /** One step down at a time, each name out of the list of the folder above. */
    private fun find(parts: List<String>): File {
        var at = dir.canonicalFile
        for (p in parts) {
            if (p !in names(at)) throw notFound()
            at = File(at, p)
            if (at.isLink()) throw notFound()
        }
        return at
    }

    private fun names(folder: File): List<String> = folder.list()?.filter { !it.startsWith(".") } ?: throw notFound()

    /** The folder above is already the real one, so a file whose real place is another one is a link. */
    private fun File.isLink(): Boolean = canonicalPath != path

    private class ReadOnly(private val f: File, override val length: Long, override val etag: String) : RangeSource {
        override fun openAt(offset: Long): InputStream = FileInputStream(f).also { it.channel.position(offset) }
    }

    companion object {
        val ROOT = FsRoot("downloads", "Downloads")

        /** As on the PC: folders first; names without regard to case, dates newest first. */
        fun <T> order(sort: FsSort, folder: (T) -> Boolean, name: (T) -> String, ms: (T) -> Long): Comparator<T> {
            val byName = compareBy<T>({ !folder(it) }, { name(it).lowercase() }, { name(it) })
            return if (sort == FsSort.Name) byName else compareBy<T> { !folder(it) }.thenByDescending { ms(it) }.then(byName)
        }

        private fun notFound() = FsRefused(404, "not_found")
    }
}
