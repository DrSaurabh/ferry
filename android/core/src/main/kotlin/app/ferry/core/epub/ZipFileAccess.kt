package app.ferry.core.epub

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/** [ZipAccess] over `java.util.zip.ZipFile` (design §5.5: the book is read in place, never extracted). */
class ZipFileAccess(file: File) : ZipAccess {
    private val zip = ZipFile(file)

    override val entries: List<ZipEntryInfo> =
        zip.entries().asSequence().map { ZipEntryInfo(it.name, it.size, it.compressedSize) }.toList()

    override fun open(rawName: String): InputStream {
        val e = zip.getEntry(rawName) ?: throw IOException("no entry")
        return zip.getInputStream(e)
    }

    override fun close() = zip.close()
}
