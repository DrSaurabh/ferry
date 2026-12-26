package app.ferry.core.device

import app.ferry.core.HostPort
import app.ferry.core.fs.FsLoc
import app.ferry.core.model.PcCaps
import app.ferry.core.model.PcInfo
import app.ferry.core.model.Peer
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.IOException

/** 2.3 (design §1.3): one device on the home network as it described itself. Only what it can do is offered. */
@Serializable
data class Device(
    val key: DeviceKey,
    /** pc | tv | phone */
    val type: String,
    val host: String,
    val port: Int,
    val version: String,
    val capabilities: List<String>,
) {
    val address: HostPort get() = HostPort(host, port)
    val canReceive: Boolean get() = type == PC || PcCaps.UPLOAD in capabilities || byCopy
    val canBrowse: Boolean get() = PcCaps.FS in capabilities

    /** A 2.2 TV: it answers discovery, but not `info`; files reach it by 2.2's copy, never by a run. */
    val byCopy: Boolean get() = type == TV && capabilities.isEmpty()

    companion object {
        const val PC = "pc"
        const val TV = "tv"
        const val PHONE = "phone"
        val TYPES = setOf(PC, TV, PHONE)
    }
}

/** A device that has just proved who it is, and a client that says so with every file ([FerryApi], `X-Ferry-To`). */
class BoundApi(val key: DeviceKey, val info: PcInfo, val api: FerryApi)

/**
 * 2.3 (design §1.2, §1.3): every Ferry device that answers, and the way to one of them. [discover] = one broadcast (the app
 * adds addresses it knows: such a [Peer] has no name and no type and is only asked). [open] makes the client of an address,
 * for the device with the id `to` if that is known.
 *
 * Rule 0: [find] never returns another device than the one asked for. Whoever sends asks `info` once more before the first
 * byte (`UploadEngine`), and the client from here names the device in every upload.
 */
class Devices(
    private val discover: suspend () -> List<Peer>,
    private val open: (HostPort, to: String?) -> FerryApi,
    private val ownId: () -> String,
    /** Catalogue event lines (`device …`); the app passes `AppGraph.event`. */
    private val event: (String, Array<out Pair<String, Any?>>) -> Unit = { _, _ -> },
) {
    private val refreshing = Mutex()
    private val _list = MutableStateFlow<List<Device>>(emptyList())

    /** One row per device. Rows stay where they are, new ones come last (design §1.2: the focus never moves). */
    val list: StateFlow<List<Device>> = _list.asStateFlow()

    /** One broadcast and one `info` per address that isn't known yet. A listed device that was not heard is asked itself. */
    suspend fun refresh() = refreshing.withLock {
        val before = _list.value
        val heard = everyone().let { peers ->
            all(peers) { p -> before.firstOrNull { knownAs(it, p) }?.renamed(p.name) ?: look(p) }
        }
        val silent = all(before.filter { b -> heard.none { it.key.key == b.key.key } }) { b ->
            look(Peer(b.key.name, b.type, b.host, b.port, b.version, 2, b.key.id))?.takeIf { it.key.key == b.key.key }
        }
        val now = heard + silent
        val rows = LinkedHashMap<String, Device>()
        for (b in before) { // a device with two addresses keeps the one it had
            val same = now.filter { it.key.key == b.key.key }
            (same.firstOrNull { it.address == b.address } ?: same.firstOrNull())?.let { rows[b.key.key] = it }
        }
        for (d in now) if (d.key.key !in rows) rows[d.key.key] = d
        _list.value = rows.values.toList()
        for (b in before) if (b.key.key !in rows) event("device", arrayOf("event" to "gone", "id" to short(b.key), "type" to b.type, "in_use" to "no"))
        if (rows.keys != before.map { it.key.key }.toSet()) event("device", arrayOf("event" to "list", "n" to rows.size))
    }

    /**
     * The device of [k] at the address where it is now, or null. Its known address first, then one broadcast. For a key that
     * is only a name, two different devices of that name are none: nobody could say which one was meant.
     */
    suspend fun find(k: DeviceKey): BoundApi? {
        val known = _list.value.filter { !it.byCopy && fits(k, it.key.id, it.key.name, it.type) }
        if (known.size == 1) bind(k, known[0].address)?.let { return it }
        val asked = everyone().filter { p ->
            if (k.id != null) p.id == null || p.id == k.id else p.name.isEmpty() || k.fits(null, p.name)
        }.sortedBy { if (it.id != null) 0 else 1 }
        val found = all(asked) { bind(k, HostPort(it.host, it.port)) }
        return if (found.map { it.key.id }.distinct().size == 1) found[0] else null
    }

    /** The device of [k] if it is the one that answers at [at], else null. `info` with a client for nobody, then the client for exactly it. */
    suspend fun bind(k: DeviceKey, at: HostPort): BoundApi? {
        val api = open(at, null)
        val info = try {
            api.info()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return null
        }
        if (!fits(k, info.id, info.name, info.deviceType)) return null
        val key = DeviceKey.of(info.id, info.name)
        return BoundApi(key, info, if (key.id != null) open(at, key.id) else api)
    }

    private suspend fun everyone(): List<Peer> {
        val own = ownId()
        return try {
            discover().filter { it.id != own }.distinctBy { it.host to it.port }
        } catch (e: IOException) {
            emptyList()
        }
    }

    private suspend fun look(p: Peer): Device? {
        val info = try {
            open(HostPort(p.host, p.port), null).info()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FerryException.Http) {
            if (e.code != 404 || p.deviceType != Device.TV) return null
            return Device(DeviceKey.of(p.id, p.name), Device.TV, p.host, p.port, p.version, emptyList())
        } catch (e: IOException) {
            return null
        }
        if (info.id == ownId() || info.deviceType !in Device.TYPES) return null
        val name = DeviceName.clean(info.name).ifEmpty { DeviceName.clean(p.name) }.ifEmpty { p.host }
        return Device(DeviceKey.of(info.id, name), info.deviceType, p.host, p.port, info.version, info.capabilities)
    }

    private fun knownAs(d: Device, p: Peer) = p.name.isNotEmpty() && d.host == p.host && d.port == p.port && d.version == p.version &&
        d.type == p.deviceType && (if (d.key.id != null) d.key.id == p.id else p.id == null && d.key.fits(null, p.name))

    private fun Device.renamed(name: String): Device {
        val n = DeviceName.clean(name)
        return if (n.isEmpty() || n == key.name) this else copy(key = key.copy(name = n))
    }

    private suspend fun <A, B : Any> all(items: List<A>, one: suspend (A) -> B?): List<B> =
        coroutineScope { items.map { async { one(it) } }.awaitAll().filterNotNull() }

    companion object {
        /** A key that is only a name was made for a 2.2 PC or TV; a phone never answered in 2.2. */
        fun fits(k: DeviceKey, id: String?, name: String, type: String): Boolean =
            k.fits(id, name) && (k.id != null || type != Device.PHONE)

        /** Logs name a device by the first four characters of its id, never by more. */
        fun short(k: DeviceKey): String? = k.id?.take(4)
    }
}

/** 2.3 (design §1.4): choices are remembered by id. Pure. */
object Choices {
    /**
     * Is [d] the device that was chosen as [stored]? By id. Without a stored id by name, or because a Ferry PC answers at
     * [lastAddress]: a PC that was renamed before this device knew its id.
     */
    fun matches(stored: DeviceKey?, d: Device, lastAddress: HostPort?): Boolean {
        if (stored?.id != null) return stored.id == d.key.id
        if (stored != null && Devices.fits(stored, d.key.id, d.key.name, d.type)) return true
        return d.type == Device.PC && lastAddress != null && d.address == lastAddress
    }

    /**
     * The folders to send to per PC: 2.2 kept them by the PC's name. The first time a PC with this name and an id answers,
     * the entry moves to the id, at the same place in the order; what is already there under the id wins.
     */
    fun migrateDest(map: Map<String, FsLoc>, d: Device): Map<String, FsLoc> = if (d.type != Device.PC) map else migrateDest(map, d.key)

    /** The same for a PC. */
    fun migrateDest(map: Map<String, FsLoc>, pc: DeviceKey): Map<String, FsLoc> {
        val id = pc.id ?: return map
        val old = map.keys.firstOrNull { !DeviceId.ok(it) && pc.copy(id = null).fits(null, it) } ?: return map
        val out = LinkedHashMap<String, FsLoc>()
        for ((k, v) in map) if (k != old) out[k] = v else if (id !in map) out[id] = v
        return out
    }
}
