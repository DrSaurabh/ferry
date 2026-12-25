package app.ferry.core.fs

import app.ferry.core.http.BytesRangeSource
import app.ferry.core.http.HttpRequest
import app.ferry.core.model.PcInfo
import app.ferry.core.sha256
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** 2.3 Ph44: a device in memory: files to look at, a place that receives, and what `FsRoutes` told its owner. */
class FsMemory(val id: String? = "0123456789abcdef") : ShareGate, ShareEvents {
    var open = true
    var note: String? = null
    val asked: MutableList<Work> = Collections.synchronizedList(mutableListOf())
    val users: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    val recv: MutableList<RecvEvent> = Collections.synchronizedList(mutableListOf())
    val serving: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    val source = Source()
    val inbox = Inbox()

    val info = PcInfo("ferry", 2, "2.3.0-dev", "Mia's phone", "phone", capabilities = listOf("fs", "upload", "sha256_trailer"),
        freeBytes = 1_000_000_000, id = id)
    val routes = FsRoutes({ info }, { listOf(source) }, { note }, inbox, this, this)

    override fun allow(req: HttpRequest, what: Work): Boolean {
        asked += what
        return open
    }

    override fun used(ip: String) { users += ip }
    override fun recv(e: RecvEvent) { recv += e }
    override fun serving(n: Int) { serving += n }

    /** path → bytes; a folder is there when a file is in it. Hidden names and links are left out, as a real source must. */
    class Source : FsSource {
        override val root = FsRoot("files", "Files")
        val files = LinkedHashMap<List<String>, ByteArray>()
        var mtimeNs = 1_700_000_000_123_456_789L
        var opens = 0
        var onOpen: () -> Unit = {}
        var lastLimit = 0

        override fun list(parts: List<String>, sort: FsSort, offset: Int, limit: Int): FsListing {
            lastLimit = limit
            val below = files.keys.filter { it.size > parts.size && it.subList(0, parts.size) == parts }
            if (parts.isNotEmpty() && below.isEmpty()) throw FsRefused(404, "not_found")
            val all = below.groupBy { it[parts.size] }.map { (n, p) ->
                if (p.any { it.size > parts.size + 1 }) FsEntry(n, FsKind.FOLDER) else FsEntry(n, "other", files.getValue(p[0]).size.toLong(), mtimeNs / 1_000_000)
            }.sortedWith(compareBy({ !it.isFolder }, { it.name.lowercase() }))
            return FsListing(listOf(root.label) + parts, all.drop(offset).take(limit), all.size)
        }

        override fun open(parts: List<String>): FsFile {
            onOpen()
            val b = files[parts] ?: throw FsRefused(404, "not_found")
            opens++
            return FsFile(parts.last(), b.size.toLong(), mtimeNs, parts.joinToString("\u0000"), BytesRangeSource(b, "${b.size}-$mtimeNs"))
        }

        override fun thumb(parts: List<String>, size: Int): ByteArray? =
            if (parts.last().endsWith(".jpg") && parts in files) byteArrayOf(0xff.toByte(), 0xd8.toByte(), (size / 8).toByte()) else null
    }

    /** Names as the design has them: same content → skipped, else the first free "name (1).ext"; never replaced. */
    class Inbox : UploadReceiver {
        val files: MutableMap<String, ByteArray> = Collections.synchronizedMap(LinkedHashMap())
        val seen: MutableList<IncomingFile> = Collections.synchronizedList(mutableListOf())
        val aborted = AtomicInteger()
        val begun = AtomicInteger()
        private val now = AtomicInteger()
        /** The most files that were being received at the same moment. */
        val most = AtomicInteger()
        var refuse: FsRefused? = null
        var onBegin: () -> Unit = {}
        var onWrite: (Int) -> Unit = {}
        var onCommit: () -> Unit = {}
        private val committing = AtomicInteger()

        override fun check(m: IncomingFile): FsRefused? {
            seen += m
            return refuse
        }

        override fun begin(m: IncomingFile): Incoming {
            onBegin()
            begun.incrementAndGet()
            val n = now.incrementAndGet()
            synchronized(most) { if (n > most.get()) most.set(n) }
            return object : Incoming {
                val out = ByteArrayOutputStream()
                var ended = false
                    set(value) { if (value && !field) now.decrementAndGet(); field = value }
                override fun write(b: ByteArray, n: Int) {
                    check(!ended)
                    onWrite(out.size())
                    out.write(b, 0, n)
                }

                override fun commit(sha256: String): Placed {
                    check(!ended)
                    check(committing.incrementAndGet() == 1) { "two commits at once" }
                    try {
                        onCommit()
                        val b = out.toByteArray()
                        check(sha256(b) == sha256)
                        val dot = m.name.lastIndexOf('.').let { if (it > 0) it else m.name.length }
                        var i = 0
                        while (true) {
                            val n = if (i == 0) m.name else m.name.substring(0, dot) + " ($i)" + m.name.substring(dot)
                            val there = files[n]
                            if (there == null) {
                                files[n] = b
                                ended = true
                                return Placed(if (i == 0) "saved" else "renamed", n, m.mtimeMs != null)
                            }
                            if (there.contentEquals(b)) {
                                ended = true
                                return Placed("skipped", n, true)
                            }
                            i++
                        }
                    } finally {
                        committing.decrementAndGet()
                    }
                }

                override fun abort() {
                    check(!ended) { "abort after the end" }
                    ended = true
                    aborted.incrementAndGet()
                }
            }
        }

        private fun sha256(b: ByteArray) = app.ferry.core.sha256(b)
    }
}
