package app.ferry.core.reader

import app.ferry.core.device.DeviceKey
import app.ferry.core.files.FileTypes
import app.ferry.core.fs.FsLoc
import kotlinx.serialization.Serializable

/**
 * 2.3 Ph57 (design §8.7, §9): one document the phone shows: a file of another device ([device], [loc]; [pc]: it was the PC in
 * use), or one that arrived here ([uri], the list Received). [key] = its SHA-256 when it is already in the phone's cache.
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
