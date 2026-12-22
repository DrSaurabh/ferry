package app.ferry

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Generated EPUB fixtures (PO218: made-up content only) for `EpubReaderTest` / `TvReachabilityTest` — a copy of
 * `:core`'s test `EpubFixtures` (androidTest can't see core's test sources) plus [install].
 */
object EpubFixtures {
    const val CONTAINER = """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""

    fun chapter(title: String, paragraphs: Int) = buildString {
        append("""<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>$title</title></head><body><h1>$title</h1>""")
        repeat(paragraphs) { append("<p>Paragraph ${it + 1} of $title. The ferry crosses the river slowly while the family reads together.</p>") }
        append("</body></html>")
    }

    fun opf(version: String, chapters: Int, doctype: Boolean = false) = buildString {
        append("""<?xml version="1.0" encoding="utf-8"?>""")
        if (doctype) append("""<!DOCTYPE package [<!ENTITY lol "lol"><!ENTITY lol2 "&lol;&lol;&lol;&lol;">]>""")
        append("""<package xmlns="http://www.idpf.org/2007/opf" version="$version" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Test book $version</dc:title></metadata><manifest>""")
        repeat(chapters) { append("""<item id="c${it + 1}" href="text/ch${it + 1}.xhtml" media-type="application/xhtml+xml"/>""") }
        append("""<item id="css" href="style.css" media-type="text/css"/></manifest><spine>""")
        repeat(chapters) { append("""<itemref idref="c${it + 1}"/>""") }
        append("</spine></package>")
    }

    /** name → bytes, in order; [stored] names are written uncompressed (the EPUB `mimetype`). */
    fun zip(files: List<Pair<String, ByteArray>>, stored: Set<String> = setOf("mimetype")): ByteArray {
        val bo = ByteArrayOutputStream()
        ZipOutputStream(bo).use { z ->
            for ((name, data) in files) {
                val e = ZipEntry(name)
                if (name in stored) {
                    e.method = ZipEntry.STORED
                    e.size = data.size.toLong()
                    e.compressedSize = data.size.toLong()
                    e.crc = CRC32().apply { update(data) }.value
                }
                z.putNextEntry(e)
                z.write(data)
                z.closeEntry()
            }
        }
        return bo.toByteArray()
    }

    fun book(version: String = "3.0", chapters: Int = 3, paragraphs: Int = 40, doctype: Boolean = false, extra: List<Pair<String, ByteArray>> = emptyList()): ByteArray =
        zip(
            listOf(
                "mimetype" to "application/epub+zip".toByteArray(),
                "META-INF/container.xml" to CONTAINER.toByteArray(),
                "OEBPS/content.opf" to opf(version, chapters, doctype).toByteArray(),
                "OEBPS/style.css" to "p { margin: 0 0 1em 0 }".toByteArray(),
            ) + (1..chapters).map { "OEBPS/text/ch$it.xhtml" to chapter("Chapter $it", paragraphs).toByteArray() } + extra,
        )

    /** META-INF/encryption.xml with one entry using [algorithm]. */
    fun encryption(algorithm: String) =
        """<?xml version="1.0"?><encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#"><enc:EncryptedData><enc:EncryptionMethod Algorithm="$algorithm"/><enc:CipherData><enc:CipherReference URI="OEBPS/text/ch1.xhtml"/></enc:CipherData></enc:EncryptedData></encryption>"""

    /** [zip] with the central-directory uncompressed size of [name] set to [size] (a lying header, M218(3)). */
    fun lie(zip: ByteArray, name: String, size: Int): ByteArray {
        val b = zip.copyOf()
        val nb = name.toByteArray()
        var i = 0
        while (i < b.size - 46) {
            if (b[i] == 0x50.toByte() && b[i + 1] == 0x4b.toByte() && b[i + 2] == 1.toByte() && b[i + 3] == 2.toByte()) {
                val nlen = (b[i + 28].toInt() and 0xff) or ((b[i + 29].toInt() and 0xff) shl 8)
                if (nlen == nb.size && b.copyOfRange(i + 46, i + 46 + nlen).contentEquals(nb)) {
                    for (k in 0 until 4) b[i + 24 + k] = ((size ushr (8 * k)) and 0xff).toByte()
                    return b
                }
            }
            i++
        }
        error("entry $name not found")
    }

    /** Writes [bytes] as the TV's cached book `cacheDir/books/<sha256>.epub` (as a verified download leaves it); the key. */
    fun install(bytes: ByteArray): String {
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        app.ferry.ui.tv.book.BookLoader.cached(AppGraph.app.cacheDir, sha).writeBytes(bytes)
        return sha
    }

    /** A reading book: 3 chapters long enough for several pages each; chapter 1 also asks for an outside image. */
    fun readingBook(): ByteArray = zip(
        listOf(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to CONTAINER.toByteArray(),
            "OEBPS/content.opf" to opf("3.0", 3).toByteArray(),
            "OEBPS/style.css" to "p { margin: 0 0 1em 0 }".toByteArray(),
            // `<img src="https://example.com/x.png">`: the reader must answer 404, never fetch it
            "OEBPS/text/ch1.xhtml" to chapter("Chapter 1", 70).replace("<h1>", """<img src="https://example.com/x.png" alt=""/><h1>""").toByteArray(),
            "OEBPS/text/ch2.xhtml" to chapter("Chapter 2", 70).toByteArray(),
            "OEBPS/text/ch3.xhtml" to chapter("Chapter 3", 70).toByteArray(),
        ),
    )
}
