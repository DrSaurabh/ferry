package app.ferry.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 2.3 (design §3.2): one file that another device sent to this phone: [from] = its name, [place] = the folder, [uri] = where
 * the gallery has it ("" = unknown). Kept in the phone's `received-list.json`.
 */
@Serializable
data class ReceivedItem(val name: String, val size: Long, val from: String, val place: String, val uri: String, @SerialName("at_ms") val atMs: Long)
