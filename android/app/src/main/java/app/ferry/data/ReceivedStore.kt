package app.ferry.data

import app.ferry.core.FerryJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/** One file that another device sent to this phone; [place] = its folder, [uri] = where the gallery has it ("" = unknown). */
@Serializable
data class ReceivedItem(val name: String, val size: Long, val from: String, val place: String, val uri: String, @SerialName("at_ms") val atMs: Long)

/** 2.3 (design §3.2): the list **Received**: the newest 100, newest first, in one small file. It only remembers; the files are the gallery's. */
class ReceivedStore(private val file: File, private val log: (String) -> Unit = {}) {
    private val lock = Any()
    private val _items by lazy { MutableStateFlow(read()) }
    val items: StateFlow<List<ReceivedItem>> get() = _items

    /** The same file sent again is listed once, at its new time. */
    fun add(i: ReceivedItem) = synchronized(lock) {
        val list = (listOf(i) + _items.value.filter { it.uri.isEmpty() || it.uri != i.uri }).take(MAX)
        _items.value = list
        val temp = File(file.path + ".new")
        try {
            temp.writeText(FerryJson.encodeToString(ListSerializer(ReceivedItem.serializer()), list))
            if (!temp.renameTo(file)) throw java.io.IOException("can't be renamed")
        } catch (e: java.io.IOException) {
            log("received list not saved: ${e.javaClass.simpleName}")
        }
    }

    private fun read(): List<ReceivedItem> = try {
        if (file.isFile) FerryJson.decodeFromString(ListSerializer(ReceivedItem.serializer()), file.readText()).take(MAX) else emptyList()
    } catch (e: Exception) { // damaged: it starts anew
        log("received list not read: ${e.javaClass.simpleName}")
        emptyList()
    }

    companion object {
        const val MAX = 100
        const val FILE = "received-list.json"
    }
}
