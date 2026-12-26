package app.ferry.core.queue

import app.ferry.core.device.DeviceKey
import app.ferry.core.device.DeviceName
import app.ferry.core.util.Hex
import app.ferry.core.FerryJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The send queue `files/send-queue.json` (plan §2.6, design §5.4, M1, M5): what a waiting send still has to deliver.
 * Pure model + codec; the app's `SendQueueStore` writes it atomically and keeps the `pending/` copies.
 */
@Serializable
data class SendQueue(
    val schema: Int = SCHEMA,
    @SerialName("created_ms") val createdMs: Long,
    val batch: String,
    val pc: QueuePc,
    val items: List<QueueItem>,
) {
    /** Items that can still be sent (not "share again"). */
    val sendable: List<QueueItem> get() = items.filter { it.state == QueueItem.TODO }

    companion object {
        const val SCHEMA = 1
    }
}

@Serializable
data class QueuePc(val id: String? = null, val name: String, val address: String? = null)

@Serializable
data class QueueItem(
    val name: String,
    val size: Long,
    @SerialName("mtime_ms") val mtimeMs: Long? = null,
    val original: Boolean = false,
    /** `media:<uri>` | `copy:pending/<file>` | `uri:<content uri>` (plan §2.6). */
    val ref: String,
    val mime: String? = null,
    val meta: QueueMeta? = null,
    /** [TODO] | [SHARE_AGAIN] (the copy did not fit, M25-C14). */
    val state: String = TODO,
    /** Not in the plan's example: the app's id of the row while this process lives (matching saved rows). */
    val id: Long = 0,
    /** 2.2 (X3, Ph27b): the chosen PC folder; absent = the Ferry inbox (2.1 files read the same). */
    val dest: app.ferry.core.fs.FsLoc? = null,
) {
    val isCopy: Boolean get() = ref.startsWith(COPY)
    val copyPath: String? get() = if (isCopy) ref.removePrefix(COPY) else null

    companion object {
        const val TODO = "todo"
        const val SHARE_AGAIN = "share_again"
        const val MEDIA = "media:"
        const val COPY = "copy:"
        const val URI = "uri:"
    }
}

@Serializable
data class QueueMeta(val taken: String? = null, val gps: String? = null, val media: Boolean = true)

/** Reading the file: [Ok], or [BadSchema] (unknown `schema` or unreadable JSON → renamed `.bad.json`, never a crash). */
sealed interface QueueRead {
    data class Ok(val queue: SendQueue) : QueueRead
    data class BadSchema(val why: String) : QueueRead
}

/**
 * 2.3 (rule 0, plan §2.6): one queue file per PC, `send-queue-<key>.json`; `<key>` = the PC's id, or `n-` and 16 hex of its name
 * for a PC whose id isn't known (2.2). Pure.
 */
object QueueFiles {
    /** 2.2's only file; taken over at the first start of 2.3. */
    const val OLD = "send-queue.json"
    private const val PREFIX = "send-queue-"
    private const val BY_NAME = "n-"

    fun fileKey(k: DeviceKey): String = k.id ?: (BY_NAME + Hex.encode(
        java.security.MessageDigest.getInstance("SHA-256").digest(DeviceName.clean(k.name).toByteArray(Charsets.UTF_8)),
    ).take(16))

    fun byName(fileKey: String): Boolean = fileKey.startsWith(BY_NAME)

    fun fileName(fileKey: String): String = "$PREFIX$fileKey.json"

    /** The key of a queue file's name; null: not one of them (also the ones put aside as `.bad.json`). */
    fun keyOfFile(name: String): String? =
        if (name.startsWith(PREFIX) && name.endsWith(".json") && !name.endsWith(".bad.json")) name.removePrefix(PREFIX).removeSuffix(".json") else null

    /** Whose queue it is. An id that isn't one is no id. */
    fun device(q: SendQueue): DeviceKey = DeviceKey.of(q.pc.id, q.pc.name)
}

object SendQueueCodec {
    fun encode(q: SendQueue): String = FerryJson.encodeToString(SendQueue.serializer(), q)

    fun decode(text: String): QueueRead = try {
        val schema = FerryJson.parseToJsonElement(text).jsonObject["schema"]?.jsonPrimitive?.int
        if (schema != SendQueue.SCHEMA) {
            QueueRead.BadSchema("schema=$schema")
        } else {
            QueueRead.Ok(FerryJson.decodeFromString(SendQueue.serializer(), text))
        }
    } catch (e: Exception) {
        QueueRead.BadSchema(e.toString())
    }
}
