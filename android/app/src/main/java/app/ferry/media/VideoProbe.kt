package app.ferry.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.ferry.AppGraph

/** A video's coded size, rotation and codec mime (U7, M7): from its first video track via [MediaExtractor]. */
data class VideoInfo(val width: Int, val height: Int, val rotation: Int, val mime: String?)

object VideoProbe {
    /** Off the main thread. null when the file can't be read. */
    fun read(ctx: Context, uri: Uri): VideoInfo? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(ctx, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue
                val rot = if (f.containsKey("rotation-degrees")) f.getInteger("rotation-degrees") else 0
                return VideoInfo(f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT), rot, mime)
            }
            null
        } catch (e: Exception) {
            AppGraph.log("cast", "video probe failed for $uri: $e")
            null
        } finally {
            ex.release()
        }
    }
}
