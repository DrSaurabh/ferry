package app.ferry.queue

import android.content.ContentResolver
import android.net.Uri
import app.ferry.core.queue.QueueItem
import app.ferry.core.queue.QueueMeta
import app.ferry.core.queue.SendQueue
import app.ferry.core.upload.Gps
import app.ferry.core.upload.ItemMeta
import app.ferry.media.PreparedItem
import java.io.File

/** Prepared items ↔ send-queue items (plan §2.6 refs). */
object QueueItems {
    fun refOf(p: PreparedItem): String {
        p.ref?.let { return it }
        val u = p.uri
        return when {
            u.scheme == ContentResolver.SCHEME_CONTENT && u.authority == "media" -> QueueItem.MEDIA + u
            else -> QueueItem.URI + u
        }
    }

    fun of(p: PreparedItem): QueueItem = QueueItem(
        name = p.name, size = p.size, mtimeMs = p.mtimeMs, original = p.original, ref = refOf(p),
        meta = p.meta?.let { QueueMeta(it.taken, it.gps.header, it.media) },
        state = if (p.meta?.shareAgain == true) QueueItem.SHARE_AGAIN else QueueItem.TODO,
        id = p.id,
        dest = p.dest,
    )

    /** The saved queue as prepared items with fresh ids; `share_again` items come back unreadable (row text). */
    fun toPrepared(q: SendQueue, filesDir: File, newId: (QueueItem) -> Long): List<PreparedItem> = q.items.mapIndexed { i, it ->
        val uri = when {
            it.isCopy -> Uri.fromFile(File(filesDir, it.copyPath!!))
            it.ref.startsWith(QueueItem.MEDIA) -> Uri.parse(it.ref.removePrefix(QueueItem.MEDIA))
            else -> Uri.parse(it.ref.removePrefix(QueueItem.URI))
        }
        val m = it.meta
        val gps = Gps.values().firstOrNull { g -> g.header == m?.gps } ?: Gps.Unknown
        val shareAgain = it.state == QueueItem.SHARE_AGAIN
        PreparedItem(
            id = newId(it), uri = uri, name = it.name, size = it.size, mtimeMs = it.mtimeMs,
            requireOriginal = it.original && it.ref.startsWith(QueueItem.MEDIA), original = it.original,
            unreadable = shareAgain,
            meta = ItemMeta(
                taken = m?.taken, gps = gps, original = it.original, media = m?.media ?: false,
                batch = "${q.batch};${i + 1};${q.items.size}", shareAgain = shareAgain,
            ),
            ref = it.ref,
            dest = it.dest,
        )
    }
}
