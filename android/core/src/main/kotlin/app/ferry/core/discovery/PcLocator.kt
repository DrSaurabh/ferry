package app.ferry.core.discovery

import app.ferry.core.HostPort
import app.ferry.core.device.Choices
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.model.PcInfo
import app.ferry.core.model.Peer
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** What the app remembers about the PC (design §3.5); `:app` backs it with SharedPreferences. */
interface PcStore {
    /** The PC that answered last time [B16]. */
    var lastKnown: HostPort?

    /** Settings → "PC address" (typed by the user). */
    var manual: HostPort?

    /** The PC the user picked when several answered; null = nobody picked one. */
    var chosenName: String?

    /**
     * 2.3 (design §1.4): that PC's id. If nobody picked one: the id of the PC used last. Null = never known (2.2). Typing an
     * address is a new choice: whoever sets [manual] to another address drops this and [chosenName].
     */
    var chosenId: String?
        get() = null
        set(_) {}

    /** The name the PC at [lastKnown] had when it answered last. */
    val lastName: String? get() = null
}

sealed interface LocateResult {
    data class Found(val api: FerryApi, val info: PcInfo) : LocateResult
    data class OldPc(val base: HostPort, val protocol: Int) : LocateResult
    data class NotFound(val candidates: List<Peer>) : LocateResult
    /** 2.2 (M232): the PC at [base] answered `403 not_home_network` (this phone is on another network). */
    data class NotHome(val base: HostPort) : LocateResult
    object NoNetwork : LocateResult
}

/**
 * Finds the PC (design §3.5): manual address → last-known → broadcast → verify `/info` → remember.
 *
 * - Manual and last-known are each tried with [quickTimeoutMs] (1.5 s). A typed address that does not answer
 *   **falls through** to last-known and broadcast; when the broadcast then finds a PC, that PC becomes
 *   last-known and the dead typed address is cleared, so a PC whose address changed is found again by itself
 *   [PB22] [H35].
 * - Broadcast replies with `device_type "pc"` are verified in order (the chosen PC first); the
 *   first that answers `/info` is used and stored as last-known.
 * - 2.3 (design §1.4): the chosen PC is known by its id, else by its name, else by its last address ([Choices]). If another PC
 *   answers at a stored address, the chosen one is looked for by broadcast first; only if it isn't there that other PC is
 *   used, as in 2.2 (the screens name it; a running send never goes there, `UploadEngine`).
 * - [discovery] null means there is no Wi-Fi/Ethernet network to broadcast on: if neither stored address
 *   answers, the result is [LocateResult.NoNetwork].
 * - `/info` with protocol < 2 → [LocateResult.OldPc] [B15] (not stored).
 * - 2.2 (M232): an address that answers `403 not_home_network` is remembered; when no PC is found, the result is
 *   [LocateResult.NotHome] (the phone says at once that it is on another network) instead of NotFound.
 */
class PcLocator(
    private val clientFor: (HostPort) -> FerryApi,
    private val discovery: DiscoveryClient?,
    private val store: PcStore,
    private val log: (String) -> Unit = {},
    private val quickTimeoutMs: Long = 1_500,
    private val peerTimeoutMs: Long = 3_000,
) {
    suspend fun locate(): LocateResult {
        val manual = store.manual
        var manualDead = false
        var notHome: LocateResult.NotHome? = null
        var other: Pair<HostPort, LocateResult.Found>? = null // answers at a stored address, but isn't the chosen PC
        if (manual != null) {
            when (val r = verify(manual, quickTimeoutMs)) {
                is LocateResult.Found -> {
                    // no id known: an address is typed after a PC was picked (picking drops it), so it is the choice
                    if (store.chosenId == null || isChosen(manual, r)) return found(manual, r, typed = true)
                    manualDead = true
                    other = manual to r
                    log("locate: another PC answers at the typed address $manual")
                }
                is LocateResult.OldPc -> return r
                is LocateResult.NotHome -> notHome = r
                else -> {
                    manualDead = true
                    log("locate: typed address $manual does not answer")
                }
            }
        }
        val last = store.lastKnown
        if (last != null && last != manual) {
            when (val r = verify(last, quickTimeoutMs)) {
                is LocateResult.Found -> {
                    if (isChosen(last, r)) return found(last, r)
                    if (other == null) other = last to r
                    log("locate: another PC answers at the last-known $last")
                }
                is LocateResult.OldPc -> return r
                is LocateResult.NotHome -> if (notHome == null) notHome = r
                else -> log("locate: last-known $last does not answer")
            }
        }
        if (discovery == null) return other?.let { found(it.first, it.second) } ?: notHome ?: LocateResult.NoNetwork
        val pcs = broadcast("pc")
        val chosen = chosen()
        val ordered = if (chosen == null) pcs else pcs.sortedBy { if (chosen.fits(it.id, it.name)) 0 else 1 } // stable
        var old: LocateResult.OldPc? = null
        for (p in ordered) {
            val hp = HostPort(p.host, p.port)
            when (val r = verify(hp, peerTimeoutMs)) {
                is LocateResult.Found -> {
                    val o = other
                    if (o != null && !isChosen(null, r)) return found(o.first, o.second)
                    if (manualDead) {
                        store.manual = null
                        log("locate: found by broadcast at $hp; forgot the typed address $manual")
                    }
                    return found(hp, r)
                }
                is LocateResult.OldPc -> if (old == null) old = r
                is LocateResult.NotHome -> if (notHome == null) notHome = r
                else -> log("locate: ${p.name} at $hp answered the broadcast but not /info")
            }
        }
        return other?.let { found(it.first, it.second) } ?: old ?: notHome ?: LocateResult.NotFound(pcs)
    }

    /** One `/info` call: Found, OldPc, NotHome (M232) or NotFound(empty). Stores nothing. */
    suspend fun verify(hp: HostPort, timeoutMs: Long = quickTimeoutMs): LocateResult {
        val api = clientFor(hp)
        return try {
            val info = api.info(timeoutMs)
            if (info.deviceType == Device.PC) LocateResult.Found(api, info) else LocateResult.NotFound(emptyList()) // 2.3: phones answer, too
        } catch (e: FerryException.OldPc) {
            LocateResult.OldPc(hp, e.protocol)
        } catch (e: FerryException.NotHome) {
            log("locate: $hp answered but refuses this network (not_home_network)")
            LocateResult.NotHome(hp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) { // every FerryException is one
            LocateResult.NotFound(emptyList())
        }
    }

    /** TVs that answer the same broadcast (`device_type "tv"`, port 8766) [P9]. Empty without a network. */
    suspend fun findTvs(): List<Peer> = if (discovery == null) emptyList() else broadcast("tv")

    private fun chosen(): DeviceKey? = if (store.chosenId == null && store.chosenName == null) null else DeviceKey(store.chosenId, store.chosenName ?: "")

    /** [at] = the last-known address it answered at. That address says something only if the chosen PC was the one there. */
    private fun isChosen(at: HostPort?, r: LocateResult.Found): Boolean {
        val c = chosen() ?: return true
        val i = r.info
        val hp = at ?: r.api.base
        val was = store.lastName
        return Choices.matches(c, Device(DeviceKey.of(i.id, i.name), i.deviceType, hp.host, hp.port, i.version, i.capabilities),
            lastAddress = at?.takeIf { was == null || c.fits(null, was) })
    }

    /** The PC used from now on; its id is learned here (design §1.4: nothing is asked after the update). */
    private fun found(hp: HostPort, r: LocateResult.Found, typed: Boolean = false): LocateResult.Found {
        val key = DeviceKey.of(r.info.id, r.info.name)
        val picked = store.chosenName != null
        if (picked && isChosen(hp.takeIf { it == store.lastKnown }, r)) {
            if (key.id != null && store.chosenId == null) store.chosenId = key.id
            if (key.name.isNotEmpty() && !DeviceKey(null, store.chosenName!!).fits(null, key.name)) store.chosenName = r.info.name // renamed
        } else if (!picked || typed) {
            if (picked) store.chosenName = null
            if (store.chosenId != key.id) store.chosenId = key.id
        }
        if (store.lastKnown != hp) store.lastKnown = hp
        return r
    }

    private suspend fun broadcast(type: String): List<Peer> {
        val d = discovery ?: return emptyList()
        val peers = try {
            d.discover()
        } catch (e: IOException) {
            log("locate: broadcast failed: $e")
            return emptyList()
        }
        return peers.filter { it.deviceType == type }
    }
}
