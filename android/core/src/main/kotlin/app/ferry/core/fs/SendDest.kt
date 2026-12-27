package app.ferry.core.fs

import app.ferry.core.device.Choices
import app.ferry.core.device.DeviceId
import app.ferry.core.device.DeviceKey
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.Calendar
import java.util.TimeZone

/**
 * 2.2 Ph27b (X3, M3, M234; design §3.4, §8.3): the Send tab's destination, pure so `DestPrefsTest` covers it.
 * The phone remembers the last used folder **per PC** (prefs value = JSON map PC id, in 2.2 its name → [FsLoc]); initially and for
 * an unknown PC it is the Ferry inbox (`root: "inbox"`, no parts). A 2.1 PC (no `dest` capability, M223) always gets
 * the inbox (the request carries no `root`).
 */
object SendDest {
    val INBOX = FsLoc("inbox")

    /** At most this many PCs are remembered (the oldest entry is dropped; rule 12: no settings screen for it). */
    const val MAX_PCS = 16

    private val json = Json { ignoreUnknownKeys = true }
    private val mapSer = MapSerializer(String.serializer(), FsLoc.serializer())

    fun isInbox(loc: FsLoc?): Boolean = loc == null || (loc.root == INBOX.root && loc.parts.isEmpty())

    fun decode(stored: String?): Map<String, FsLoc> =
        if (stored.isNullOrBlank()) emptyMap() else try {
            json.decodeFromString(mapSer, stored)
        } catch (e: Exception) {
            emptyMap() // a broken value never blocks sending: the inbox
        }

    fun encode(map: Map<String, FsLoc>): String = json.encodeToString(mapSer, map)

    /** The remembered folder for [pc] (its id, or the name of a 2.2 PC), else the inbox. */
    fun remembered(stored: String?, pc: String?): FsLoc = pc?.let { decode(stored)[it] } ?: INBOX

    /** 2.3 (design §1.4): the folder of the PC [pc]: under its id, or still under its name (2.2; [moved] comes a moment later). */
    fun remembered(stored: String?, pc: DeviceKey?): FsLoc {
        val map = decode(stored)
        if (pc?.id != null) return Choices.migrateDest(map, pc)[pc.id] ?: INBOX
        return map.entries.firstOrNull { pc != null && isName(it.key, pc) }?.value ?: INBOX
    }

    /** As [remember], under the PC's id; a 2.2 PC has only its name. */
    fun remember(stored: String?, pc: DeviceKey, loc: FsLoc): String =
        remember(encode(Choices.migrateDest(decode(stored), pc).filterKeys { pc.id != null || !isName(it, pc) }), pc.id ?: pc.name, loc)

    /** The new prefs value when [pc] has answered and its folder was kept under its name so far; null = nothing to move. */
    fun moved(stored: String?, pc: DeviceKey): String? {
        val map = decode(stored)
        return Choices.migrateDest(map, pc).takeIf { it != map }?.let(::encode)
    }

    private fun isName(key: String, pc: DeviceKey) = !DeviceId.ok(key) && pc.fits(null, key)

    /** The new prefs value after sending to [loc] on [pc]; the most recent PC goes last, oldest dropped past [MAX_PCS]. */
    fun remember(stored: String?, pc: String, loc: FsLoc): String {
        val m = LinkedHashMap(decode(stored))
        m.remove(pc)
        m[pc] = loc
        while (m.size > MAX_PCS) m.remove(m.keys.first())
        return encode(m)
    }

    /**
     * Where the files go: [chosen] for a PC that takes destinations ([pcTakesDest] = capability `dest`), else the inbox
     * (null = no `root` in the request). M3 "Each phone gets its own folder" applies **only** to the inbox:
     * `inbox › <phone name>` (made with `fs/mkdir` before the first file).
     */
    fun target(chosen: FsLoc, pcTakesDest: Boolean, perPhone: Boolean, phoneName: String): FsLoc? = when {
        !pcTakesDest -> null
        isInbox(chosen) && perPhone && phoneName.isNotBlank() -> FsLoc(INBOX.root, listOf(phoneName))
        isInbox(chosen) -> null
        else -> chosen
    }

    /** Chip text `<PC name> › <folder name>` (design §3.4); the root's label when no folder below it. */
    fun chipText(pcName: String, loc: FsLoc, rootLabel: String): String = "$pcName › ${loc.name ?: rootLabel}"

    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** M234: the New folder field's prefill = the date of the first pick ("3 Dec 2026"), no picks → today. */
    fun newFolderName(firstPickMs: Long?, nowMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val c = Calendar.getInstance(zone)
        c.timeInMillis = firstPickMs ?: nowMs
        return "${c.get(Calendar.DAY_OF_MONTH)} ${MONTHS[c.get(Calendar.MONTH)]} ${c.get(Calendar.YEAR)}"
    }
}
