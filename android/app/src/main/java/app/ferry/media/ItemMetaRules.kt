package app.ferry.media

import app.ferry.core.upload.Gps
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * What the phone tells the PC about a photo/video (Ph14, plan §2.7, L5, PO11, PS5). Pure Kotlin (`ItemMetaTest`);
 * the reading (ExifInterface, MediaMetadataRetriever, MediaStore) is in `UploadItemFactory`.
 */
object ItemMetaRules {
    /** Photos: EXIF DateTimeOriginal, else DateTime [PS5], else MediaStore DATE_TAKEN (ms) in the phone's time zone. */
    fun taken(exifOriginal: String?, exifDateTime: String?, dateTakenMs: Long?, tz: TimeZone = TimeZone.getDefault()): String? =
        ShareResolver.exifDate(exifOriginal) ?: ShareResolver.exifDate(exifDateTime) ?: dateTakenMs?.takeIf { it > 0 }?.let {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = tz }.format(Date(it))
        }

    /**
     * [withoutLocation] = the user chose "Send without location" (the plain, redacted stream) → `removed`;
     * [hasGps] null = the bytes could not be read as EXIF → `unknown`.
     */
    fun photoGps(hasGps: Boolean?, withoutLocation: Boolean): Gps = when {
        withoutLocation -> Gps.Removed
        hasGps == null -> Gps.Unknown
        hasGps -> Gps.Yes
        else -> Gps.No
    }

    /**
     * 2.2 (B11, M217(3)): GPS of a photo from the **raw** EXIF attribute strings (`TAG_GPS_LATITUDE`, `…_REF`,
     * `TAG_GPS_LONGITUDE`, `…_REF`; rationals as ExifInterface writes them, "51/1,30/1,1234/100"), never from
     * `getLatLong()` (which turns zeroed tags into 0°, 0° = "GPS yes"). `Removed` = latitude and longitude all zero
     * (`0/1,0/1,0/1`), a `0/0` component, only one of the two, or a `REF` without values; `No` = no GPS tags;
     * `Unknown` = values that don't parse.
     */
    fun gpsRaw(lat: String?, latRef: String?, lon: String?, lonRef: String?): Gps {
        val la = lat?.trim()?.takeIf { it.isNotEmpty() }
        val lo = lon?.trim()?.takeIf { it.isNotEmpty() }
        if (la == null && lo == null) {
            return if (!latRef.isNullOrBlank() || !lonRef.isNullOrBlank()) Gps.Removed else Gps.No
        }
        if (la == null || lo == null) return Gps.Removed
        val a = rationals(la) ?: return Gps.Unknown
        val b = rationals(lo) ?: return Gps.Unknown
        if ((a + b).any { it.first == 0L && it.second == 0L }) return Gps.Removed
        if (a.all { it.first == 0L } && b.all { it.first == 0L }) return Gps.Removed
        return Gps.Yes
    }

    /** "51/1,30/1,0/1" → [(51,1),(30,1),(0,1)]; a plain number counts as n/1; null = not parseable. */
    private fun rationals(v: String): List<Pair<Long, Long>>? {
        val out = ArrayList<Pair<Long, Long>>()
        for (part in v.split(',')) {
            val p = part.trim()
            if (p.isEmpty()) return null
            val num = p.substringBefore('/').trim()
            val den = if ('/' in p) p.substringAfter('/').trim() else "1"
            val n = num.toLongOrNull() ?: num.toDoubleOrNull()?.let { if (it == 0.0) 0L else 1L } ?: return null
            val d = den.toLongOrNull() ?: return null
            out += n to d
        }
        return out
    }

    /** Photos (2.2): the raw-attribute result, or `unknown` when the bytes had no readable EXIF. */
    fun photoGpsRaw(raw: Gps?, withoutLocation: Boolean): Gps = when {
        withoutLocation -> Gps.Removed
        else -> raw ?: Gps.Unknown
    }

    /**
     * Videos: `METADATA_KEY_LOCATION` ("+51.5074-000.1278/"). Without the original the platform hides the location,
     * so "none" only means `no` when the original was read.
     */
    fun videoGps(location: String?, original: Boolean, withoutLocation: Boolean): Gps = when {
        withoutLocation -> Gps.Removed
        !location.isNullOrBlank() -> Gps.Yes
        original -> Gps.No
        else -> Gps.Unknown
    }

    /** `X-Ferry-Batch` value: "<id>;<i>;<n>", i from 1. */
    fun batch(id: String, index: Int, count: Int): String = "$id;${index + 1};$count"

    /** 4 hex characters per send. */
    fun newBatchId(random: java.util.Random = java.util.Random()): String = "%04x".format(random.nextInt(0x10000))
}
