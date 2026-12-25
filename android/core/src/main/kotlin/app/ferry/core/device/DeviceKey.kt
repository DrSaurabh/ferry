package app.ferry.core.device

import kotlinx.serialization.Serializable

/** 2.3 (design §1.3): which device a choice, a send or a queue belongs to. A 2.2 device has no id: then its name counts. */
@Serializable
data class DeviceKey(val id: String?, val name: String) {
    val key: String get() = id ?: "name:$name"

    /**
     * Rule 0 (design §1.4, §1.7): is the device that says [id] and [name] the one of this key? With an id only the id
     * counts. A key made from a name fits by name, also when that device has an id by now.
     */
    fun fits(id: String?, name: String): Boolean =
        if (this.id != null) this.id == id else DeviceName.clean(this.name) == DeviceName.clean(name)

    /** Nobody yet: the PC of a first send that wasn't found so far. */
    val unknown: Boolean get() = id == null && name.isBlank()

    companion object {
        /** The key of a device as it describes itself; an id that isn't one is no id. */
        fun of(id: String?, name: String) = DeviceKey(id?.takeIf(DeviceId::ok), DeviceName.clean(name))
    }
}
