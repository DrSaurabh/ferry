package app.ferry.queue

import android.content.Context
import android.net.Uri
import app.ferry.core.queue.QueueItem
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/** [CopyFs] over `files/` and the content resolver (M1 copies). */
class AndroidCopyFs(private val ctx: Context) : CopyFs {
    private val dir: File = ctx.filesDir

    override fun freeBytes(): Long = dir.usableSpace

    override fun open(item: QueueItem): InputStream {
        val uri = Uri.parse(item.ref.removePrefix(QueueItem.URI))
        return ctx.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
    }

    override fun write(path: String, src: InputStream) {
        val f = File(dir, path)
        f.parentFile?.mkdirs()
        f.outputStream().use { src.copyTo(it, 256 * 1024) }
    }

    override fun exists(path: String): Boolean = File(dir, path).exists()

    override fun delete(path: String) {
        File(dir, path).delete()
    }
}
