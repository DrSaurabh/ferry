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
