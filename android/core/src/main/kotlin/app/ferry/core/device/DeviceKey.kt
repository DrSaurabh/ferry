package app.ferry.core.device

import kotlinx.serialization.Serializable

/** 2.3 (design §1.3): which device a choice, a send or a queue belongs to. A 2.2 device has no id: then its name counts. */
@Serializable
data class DeviceKey(val id: String?, val name: String) {
    val key: String get() = id ?: "name:$name"
}
