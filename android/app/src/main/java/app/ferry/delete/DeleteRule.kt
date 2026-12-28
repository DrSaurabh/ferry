package app.ferry.delete

import app.ferry.core.Limits23
import app.ferry.core.device.Device
import app.ferry.core.fs.FsLoc
import app.ferry.core.upload.ItemRow
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.LocationLoss
import app.ferry.core.upload.UploadTarget

/** Why a photo stays on the phone; [code] is what the log says. */
enum class Keep(val code: String) {
    NoLocation("no_location"),
    Changed("changed"),
    NotConfirmed("not_confirmed"),
    TooSlow("too_slow"),
    NotInGallery("not_in_gallery"),
    /** Another PC's waiting queue still needs it (CS302). */
    Waiting("waiting"),
}

/**
 * A photo as it is at this moment: what the gallery says, and what the opened original itself says ([fileSize] -1 = the original
 * can't be opened). An edit that the gallery hasn't noticed yet shows in the file.
 */
data class Stamp(val size: Long, val modifiedS: Long, val generation: Long, val fileSize: Long, val fileModifiedNs: Long)

/** [sha256] of the whole file, and how many bytes that were. */
data class Sum(val sha256: String, val bytes: Long)

/** What the PC says about one copy. */
sealed interface PcSays {
    class Has(val sum: Sum) : PcSays
    /** It is there, but gives no checksum of this file (gone, moved, refused). */
    object No : PcSays
    object Slow : PcSays
    /** The PC itself doesn't answer any more, or another device does. */
    object Gone : PcSays
}

/** A photo or video of this phone that may be deleted if its copy proves to be the same: [id] and [uri] in the gallery, [loc] on the PC. */
data class Candidate(val id: Long, val uri: String, val size: Long, val loc: FsLoc)

/** Compared equal: this is what both sides were at that moment. */
class Checked(val item: Candidate, val stamp: Stamp, val sum: Sum)

/**
 * 2.3 Ph52 (rule 0, clause 7; design §7), pure: **a photo may go only if the checksum of the phone's original, read now, equals the
 * checksum of the PC's file, read now; and right before Android's question both are still the same files.** In any doubt it stays.
 */
object DeleteRule {
    /** Android 11: the first with a trash and one question for many (H230). Below it there is no button. */
    const val FIRST_SDK = 30
    /** Files over 500 MB are compared one at a time. */
    const val BIG_BYTES = 500L * 1_000_000
    /** Groups aren't halved further than this. */
    const val SMALLEST_GROUP = 50

    class Plan(val candidates: List<Candidate>, val left: Map<Keep, Int>)

    /** A send that can have a delete button at all: Android 11, to a PC that is known by its id. */
    fun mayOffer(target: UploadTarget, sdk: Int): Boolean = sdk >= FIRST_SDK && target.type == Device.PC && target.key.id != null

    /**
     * The gallery's id in the address an item was read from (`QueueItem.ref`), or null: Android's photo picker, a copy, another
     * app's address, a file that isn't a photo or video.
     */
    fun mediaId(ref: String?): Long? = MEDIA.matchEntire(ref.orEmpty())?.groupValues?.get(1)?.toLongOrNull()

    private val MEDIA = Regex("""media:content://media/(?!internal/)[0-9A-Za-z_-]+/(?:images|video)/media/(\d{1,18})""")

    /** Why [row] can't go whatever a check would say; null = a candidate. */
    fun reason(row: ItemRow, ref: String?): Keep? {
        if (mediaId(ref) == null) return Keep.NotInGallery
        if (row.meta?.original != true || LocationLoss.lost(row.original, row.meta)) return Keep.NoLocation
        return if (locOf(row) == null) Keep.NotConfirmed else null
    }

    fun candidate(row: ItemRow, ref: String?, target: UploadTarget, sdk: Int): Boolean =
        mayOffer(target, sdk) && isMedia(row) && reason(row, ref) == null

    /** Other files that were sent along are never deleted and never counted. */
    private fun isMedia(row: ItemRow) = row.meta?.media == true

    private fun locOf(row: ItemRow): FsLoc? = when (val s = row.status) {
        is ItemStatus.Saved -> s.loc.takeIf { s.verified }
        is ItemStatus.AlreadyOnPc -> s.loc
        else -> null
    }

    /** What the check starts with. The same photo picked twice counts once; if one of its rows is good, that one counts.
     * [waiting] = the gallery ids that a queue for another PC still has to send. */
    fun plan(rows: List<ItemRow>, refs: Map<Long, String>, target: UploadTarget, sdk: Int, waiting: Set<Long> = emptySet()): Plan {
        if (!mayOffer(target, sdk)) return Plan(emptyList(), emptyMap())
        val media = rows.filter(::isMedia)
        val good = LinkedHashMap<Long, Candidate>()
        for (r in media) {
            val ref = refs[r.id]
            if (candidate(r, ref, target, sdk)) mediaId(ref)!!.let { id -> if (id !in waiting) good.getOrPut(id) { Candidate(id, ref!!.removePrefix("media:"), r.size, locOf(r)!!) } }
        }
        val left = LinkedHashMap<Any, Keep>()
        for (r in media) {
            val id = mediaId(refs[r.id])
            if (id != null && id in good) continue
            (reason(r, refs[r.id]) ?: Keep.Waiting.takeIf { id in waiting })?.let { left.putIfAbsent(id ?: "row ${r.id}", it) }
        }
        return Plan(good.values.toList(), left.values.groupingBy { it }.eachCount())
    }

    /**
     * One comparison; null = the same on both sides, the photo may go. [before] and [after] are the photo before it was read and
     * after both sides have answered (null = not in the gallery); [phone] is null if the original couldn't be read.
     */
    fun verdict(before: Stamp?, phone: Sum?, pc: PcSays, after: Stamp?): Keep? = when {
        before == null || after == null -> Keep.NotInGallery
        before != after -> Keep.Changed
        before.fileSize < 0 || phone == null -> Keep.NotConfirmed
        phone.bytes != before.fileSize -> Keep.Changed
        pc is PcSays.Slow -> Keep.TooSlow
        pc !is PcSays.Has || !SHA.matches(phone.sha256) -> Keep.NotConfirmed
        pc.sum.bytes != phone.bytes || !pc.sum.sha256.equals(phone.sha256, ignoreCase = true) -> Keep.Changed
        else -> null
    }

    private val SHA = Regex("[0-9a-f]{64}")

    /** The last look: the PC's file still has the checksum that was compared, and the photo is the one that was read. */
    fun lastLook(c: Checked, pc: PcSays, now: Stamp?): Keep? = verdict(c.stamp, c.sum, pc, now)

    /** How often Android will ask for [n]. */
    fun questions(n: Int): Int = (n + Limits23.TRASH_GROUP - 1) / Limits23.TRASH_GROUP

    /** The next smaller group after one of [n] couldn't be asked for; null = give up. */
    fun smaller(n: Int): Int? = if (n <= SMALLEST_GROUP) null else maxOf(SMALLEST_GROUP, n / 2)

    /** `no_location:1,changed:2`, for the log. */
    fun inLog(left: Map<Keep, Int>): String? = left.filterValues { it > 0 }.entries.joinToString(",") { "${it.key.code}:${it.value}" }.ifEmpty { null }
}
