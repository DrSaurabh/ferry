package app.ferry.ui.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.util.LruCache
import app.ferry.AppGraph
import app.ferry.core.files.FileTypes
import java.io.ByteArrayOutputStream
import java.io.File

/** 2.3 Ph53: small pictures of the photos and videos that were copied to this TV, for its own row and for other devices. */
object TvPictures {
    private val kept = LruCache<String, Bitmap>(40)

    fun has(name: String): Boolean = FileTypes.of(name).let { it == FileTypes.Open.Photo || it == FileTypes.Open.Video }

    /** About [px] pixels, turned as the photo says; null = no picture can be made. One at a time: a stick has little memory. */
    @Synchronized fun of(f: File, px: Int): Bitmap? {
        val key = "${f.name}|${f.length()}|${f.lastModified()}|$px"
        kept.get(key)?.let { return it }
        val b = try {
            when (FileTypes.of(f.name)) {
                FileTypes.Open.Photo -> photo(f, px)
                FileTypes.Open.Video -> video(f, px)
                else -> null
            }
        } catch (e: Exception) {
            AppGraph.log("tv", "no small picture: ${e.javaClass.simpleName}")
            null
        } ?: return null
        kept.put(key, b)
        return b
    }

    fun jpeg(f: File, px: Int): ByteArray? = of(f, px)?.let { b -> ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray() }

    private fun photo(f: File, px: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        o.inSampleSize = 1
        while (maxOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= px) o.inSampleSize *= 2
        o.inJustDecodeBounds = false
        val b = BitmapFactory.decodeFile(f.path, o) ?: return null
        val turn = when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        return shrink(b, px, turn)
    }

    private fun video(f: File, px: Int): Bitmap? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.path)
            return (r.getFrameAtTime(1_000_000) ?: r.frameAtTime)?.let { shrink(it, px, 0f) }
        } finally {
            r.release()
        }
    }

    private fun shrink(b: Bitmap, px: Int, turn: Float): Bitmap {
        val s = minOf(1f, px.toFloat() / maxOf(b.width, b.height))
        if (s == 1f && turn == 0f) return b
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postScale(s, s); postRotate(turn) }, true)
    }
}
