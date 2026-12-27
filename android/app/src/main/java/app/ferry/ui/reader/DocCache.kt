package app.ferry.ui.reader

import app.ferry.core.FerryJson
import app.ferry.core.device.DeviceKey
import app.ferry.core.files.FileTypes
import app.ferry.core.fs.FsLoc
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException

/**
 * 2.3 Ph57 (design §8.7, §9): one document the phone shows: a file of another device ([device], [loc]; [pc]: it was the PC in
 * use), or one that arrived here ([uri], the list Received). [key] = its SHA-256 when it is already in the [DocCache].
 */
@Serializable
data class DocRef(
    val name: String, val size: Long, val mtimeMs: Long = 0,
    val device: DeviceKey? = null, val pc: Boolean = false, val loc: FsLoc? = null, val uri: String? = null,
    val key: String? = null,
) {
    val open: FileTypes.Open get() = FileTypes.of(name)

    /** The kind as the log and the reader call it. */
    val kind: String get() = FileTypes.kind(name)

    /** The same file as far as its device's list says: place, size and date. */
    fun same(o: DocRef) = device?.key == o.device?.key && loc == o.loc && uri == o.uri && size == o.size && mtimeMs == o.mtimeMs && name == o.name
}

/** Which copies stay (pure, `DocCacheTest`). */
object DocCacheRule {
    const val KEEP = 5
    const val MAX_BYTES = 300L * 1024 * 1024

    /** [newestFirst]: the newest always stays, then as many as are allowed, 300 MB together. */
    fun stay(newestFirst: List<DocRef>): List<DocRef> {
        var left = MAX_BYTES
        val out = ArrayList<DocRef>()
        for (d in newestFirst) {
            if (out.size == KEEP) break
            if (out.isNotEmpty() && d.size > left) continue
            left -= d.size
            out += d
        }
        return out
    }
}

/**
 * The phone's copies of the documents looked at last, in Ferry's own cache: `<sha256>.<ending>` and `list.json` (newest
 * first). Only checked copies get in ([keep]); Android may empty the folder at any time. Any thread.
 */
class DocCache(val dir: File, private val log: (String) -> Unit = {}) {
    private val index = File(dir, "list.json")

    /** Its own name for every copy that is on its way: two may overlap. */
    fun newPart(): File {
        dir.mkdirs()
        return File(dir, "$PART${System.nanoTime()}.part")
    }

    fun file(d: DocRef): File = File(dir, d.key.orEmpty() + when (d.open) {
        FileTypes.Open.Pdf -> ".pdf"
        FileTypes.Open.Book -> ".epub"
        else -> ".txt"
    })

    /** The documents that are here, newest first. */
    @Synchronized
    fun list(): List<DocRef> = read().filter { it.key != null && KEY.matches(it.key) && file(it).isFile }

    fun find(d: DocRef): DocRef? = list().firstOrNull { it.same(d) }

    /** [part] is the checked copy of [d], whose key is known: it is kept, the oldest go. */
    @Synchronized
    fun keep(part: File, d: DocRef): DocRef {
        val dest = file(d)
        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) throw IOException("cannot keep $part")
        put(d)
        return d
    }

    /** [d] was opened just now. */
    @Synchronized
    fun put(d: DocRef) {
        val all = listOf(d) + list().filter { it.key != d.key }
        val stay = DocCacheRule.stay(all)
        val names = stay.mapTo(HashSet()) { file(it).name }
        try {
            val tmp = File(dir, "list.tmp")
            tmp.writeText(FerryJson.encodeToString(ListSerializer(DocRef.serializer()), stay))
            if (!tmp.renameTo(index)) throw IOException("cannot replace the list")
        } catch (e: IOException) { // then they aren't offered again; reading goes on
            log("list of documents not written: $e")
        }
        dir.listFiles()?.forEach { f -> if (f.name != index.name && !f.name.endsWith(".part") && f.name !in names) f.delete() }
    }

    @Synchronized
    fun clear() { dir.listFiles()?.forEach { it.delete() } }

    private fun read(): List<DocRef> = try {
        if (index.isFile) FerryJson.decodeFromString(ListSerializer(DocRef.serializer()), index.readText()) else emptyList()
    } catch (e: Exception) { // a list of another version: the copies go with the next one that is kept
        log("list of documents not readable: ${e.javaClass.simpleName}")
        emptyList()
    }

    companion object {
        const val PART = "copy-"
        private val KEY = Regex("^[0-9a-f]{64}$")
    }
}
