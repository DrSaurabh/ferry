package app.ferry.share

import android.content.Context
import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.Incoming
import app.ferry.core.fs.IncomingFile
import app.ferry.core.fs.Placed
import app.ferry.core.fs.UploadReceiver
import app.ferry.core.net.FerryException
import app.ferry.media.DownloadSinks
import app.ferry.media.PlacingSink
import java.io.IOException
import java.io.OutputStream

/**
 * 2.3 (design §3.2): what other devices send to this phone: photos to `Pictures/Ferry`, videos to `Movies/Ferry`, everything
 * else to `Download/Ferry`. The same way as Save to phone ([DownloadSinks.sink]); only here a file that is there already with
 * the same content is not kept twice. An arrived APK or program is a file like any other: nothing is opened or installed.
 */
class PublicReceiver(ctx: Context) : UploadReceiver {
    private val ctx = ctx.applicationContext

    override fun check(m: IncomingFile): FsRefused? {
        if (!DownloadSinks.mayWrite(ctx)) return FsRefused(403, "no_access")
        return try {
            DownloadSinks.checkSpace(DownloadSinks.Place.Downloads.folder(), m.size)
            null
        } catch (e: FerryException.NotEnoughSpace) {
            FsRefused(507, "disk_full")
        }
    }

    override fun begin(m: IncomingFile): Incoming {
        DownloadSinks.awaitCleanup() // what arrives now must not be taken for a leftover
        return Arriving(DownloadSinks.sink(ctx, m.name, DownloadSinks.Place.forName(m.name), m.mtimeMs))
    }

    private class Arriving(private val sink: PlacingSink) : Incoming {
        private val out: OutputStream = try {
            sink.open()
        } catch (e: Exception) {
            sink.abort()
            throw e
        }

        override fun write(b: ByteArray, n: Int) = out.write(b, 0, n)

        override fun commit(sha256: String): Placed {
            out.close() // written through to the storage first
            return sink.place(sha256)
        }

        override fun abort() {
            try {
                out.close()
            } catch (e: IOException) {
                // it goes anyway
            }
            sink.abort()
        }
    }
}
