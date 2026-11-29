package app.ferry.media

/**
 * Share → MediaStore resolution (design §5.2 + M4, M25-C11; plan §1.4 [PS15]). Pure Kotlin over a [MediaLookup]
 * (JVM-tested by `ShareResolverTest`; the Android side is `MediaStoreLookup`). URIs are plain strings here.
 *
 * Steps (logged as `share.resolve step=`, B145):
 * - `1` a MediaStore URI `content://media/<volume>/…/<id>` (not the photo picker's `content://media/picker…`):
 *   the Files table gives the MEDIA_TYPE (image / video) of that id.
 * - `2` another authority: `MediaStore.getMediaUri` (API 29+), else the 2.0 `_data` path lookup (kept so the 2.0
 *   share tests behave as before [PS15]).
 * - `3` name + size in MediaStore images/videos, the date taken equal when both sides know it, **exactly one**
 *   candidate; two or more → sent as shared.
 * - `none` → the shared stream as it is.
 * The location note ([Resolution.note]) needs evidence: not resolved **and** the stream has EXIF Make/Model **and**
 * no GPS (M4).
 */
object ShareResolver {
    enum class Kind { Image, Video }

    data class Ref(val id: Long, val kind: Kind)

    /** What the shared stream says about itself (OpenableColumns + EXIF of its first bytes). */
    data class StreamFacts(
        val name: String?,
        val size: Long?,
        /** EXIF DateTimeOriginal, else DateTime, as "yyyy-MM-dd HH:mm:ss"; null = unknown / not a photo. */
        val taken: String?,
        val hasMakeModel: Boolean,
        /** null = not readable (not a JPEG/HEIC, or no EXIF). */
        val hasGps: Boolean?,
    )

    data class Candidate(val ref: Ref, val taken: String?)

    interface MediaLookup {
        /** Step 1: MEDIA_TYPE of a Files-table id; null = not an image/video or not found. */
        fun kindOf(id: Long): Kind?
        /** Step 2: `MediaStore.getMediaUri` (29+), any failure = null. */
        fun mediaUri(uri: String): Ref?
        /** Step 2 (2.0): the provider's `_data` column matched in the Files table. */
        fun dataPath(uri: String): Ref?
        fun stream(uri: String): StreamFacts?
        /** Step 3: MediaStore images/videos with this display name and size. */
        fun candidates(name: String, size: Long): List<Candidate>
        /** Size of the resolved row's original (null = can't tell). */
        fun size(ref: Ref): Long?
    }

    data class Resolution(
        val ref: Ref?,
        val step: String,
        val candidates: Int,
        val sizesEqual: Boolean?,
        val gpsInStream: Boolean?,
        val note: Boolean,
    )

    class Shape(val scheme: String, val authority: String, val segments: List<String>)

    fun shape(uri: String): Shape {
        val scheme = uri.substringBefore(':', "")
        val rest = uri.substringAfter("://", "").substringBefore('?').substringBefore('#')
        val authority = rest.substringBefore('/')
        val segs = rest.substringAfter('/', "").split('/').filter { it.isNotEmpty() }
        return Shape(scheme, authority, segs)
    }

    fun isMediaStore(s: Shape) = s.scheme == "content" && s.authority == "media"

    /** The photo picker's URIs (`content://media/picker/…`, `picker_get_content`) are not MediaStore ids (C11). */
    fun isPicker(s: Shape) = isMediaStore(s) && s.segments.firstOrNull()?.startsWith("picker") == true

    /** E.g. "/root/DCIM/#####/[star].jpg": digits → '#', file names → "*" + ext, long segments → "…" (no names/ids logged). */
    fun pathShape(s: Shape): String = "/" + s.segments.joinToString("/") { seg ->
        when {
            seg.all { it.isDigit() } -> "#".repeat(seg.length.coerceAtMost(12))
            seg.contains('.') -> "*." + seg.substringAfterLast('.').take(5)
            seg.length > 24 -> "…"
            else -> seg
        }
    }

    fun resolve(uri: String, l: MediaLookup): Resolution {
        val s = shape(uri)
        val facts = l.stream(uri)
        var step = "none"
        var cands = 0
        var ref: Ref? = null
        if (isMediaStore(s) && !isPicker(s)) {
            val id = s.segments.lastOrNull()?.toLongOrNull()
            if (id != null) l.kindOf(id)?.let { ref = Ref(id, it); step = "1" }
        } else if (s.scheme == "content") {
            (l.mediaUri(uri) ?: l.dataPath(uri))?.let { ref = it; step = "2" }
            if (ref == null && facts?.name != null && facts.size != null && facts.size >= 0) {
                val all = l.candidates(facts.name, facts.size)
                val matching = all.filter { c -> c.taken == null || facts.taken == null || c.taken == facts.taken }
                cands = matching.size
                if (matching.size == 1) {
                    ref = matching[0].ref
                    step = "3"
                }
            }
        }
        val r = ref
        val sizesEqual = if (r != null && facts?.size != null) l.size(r)?.let { it == facts.size } else null
        val note = r == null && facts != null && facts.hasMakeModel && facts.hasGps == false
        return Resolution(r, step, cands, sizesEqual, facts?.hasGps, note)
    }

    /** "2025:01:01 12:00:00" (EXIF) → "2025-01-01 12:00:00"; anything else → null. */
    fun exifDate(v: String?): String? {
        val t = v?.trim() ?: return null
        val m = Regex("""^(\d{4}):(\d{2}):(\d{2})[ T](\d{2}):(\d{2}):(\d{2})""").find(t) ?: return null
        val (y, mo, d, h, mi, se) = m.destructured
        if (y == "0000") return null
        return "$y-$mo-$d $h:$mi:$se"
    }
}
