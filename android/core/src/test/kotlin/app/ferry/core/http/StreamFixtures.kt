package app.ferry.core.http

import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.FsRoutes
import app.ferry.core.fs.Incoming
import app.ferry.core.fs.IncomingFile
import app.ferry.core.fs.Placed
import app.ferry.core.fs.RecvEvent
import app.ferry.core.fs.ShareEvents
import app.ferry.core.fs.ShareGate
import app.ferry.core.fs.UploadReceiver
import app.ferry.core.fs.Work
import app.ferry.core.model.PcInfo
import app.ferry.core.util.Hex
import java.io.InputStream
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/** Test data of the streaming tests (2.3 Ph44): bytes made on the fly, a receiver that only hashes, the memory used. */
object StreamFixtures {
    /** Just over 2 GB, so that an Int anywhere on the way shows. */
    const val TWO_GB = (2L shl 30) + 12_345

    private const val BLOCK = 1 shl 20
    private val pattern = ByteArray(BLOCK).also { java.util.Random(44).nextBytes(it) }

    /** [size] bytes; every megabyte differs from the others by its number, so a lost, doubled or swapped piece changes the hash. */
    fun source(size: Long, seed: Int = 0): InputStream = object : InputStream() {
        private var pos = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos >= size) return -1
            val at = (pos % BLOCK).toInt()
            val n = minOf(len.toLong(), size - pos, (BLOCK - at).toLong()).toInt()
            System.arraycopy(pattern, at, b, off, n)
            if (at < 8) {
                val block = pos / BLOCK + seed * 1_000_003L
                for (i in at until minOf(8, at + n)) b[off + i - at] = (block ushr (8 * i)).toByte()
            }
            pos += n
            return n
        }
    }

    fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return Hex.encode(md.digest())
            md.update(buf, 0, n)
        }
    }

    /**
     * What a phone's receiver does without the disk: hash the first `length - 64` bytes, compare them with the trailer.
     * [placed] and [aborted] hold the outcome of every upload; [pauseMs] after every megabyte = slow storage.
     */
    class HashingReceiver(private val pauseMs: Long = 0) : StreamHandler {
        val placed = java.util.Collections.synchronizedList(mutableListOf<String>())
        val aborted = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val received = AtomicLong()

        override fun handle(req: HttpRequest, length: Long, body: InputStream, res: HttpResponder) {
            val size = length - 64
            var got = 0L
            val md = MessageDigest.getInstance("SHA-256")
            try {
                val buf = ByteArray(64 * 1024)
                var pause = BLOCK.toLong()
                while (got < size) {
                    val n = body.read(buf, 0, minOf(buf.size.toLong(), size - got).toInt())
                    if (n < 0) throw IllegalStateException("the body ended without an error")
                    md.update(buf, 0, n)
                    got += n
                    received.addAndGet(n.toLong())
                    if (pauseMs > 0 && got >= pause) {
                        pause += BLOCK
                        Thread.sleep(pauseMs)
                    }
                }
                val trailer = String(body.readFully(64), Charsets.ISO_8859_1)
                if (body.read() != -1) throw IllegalStateException("more than Content-Length")
                if (trailer != Hex.encode(md.digest())) {
                    aborted += got
                    res.json(422, """{"result":"error","reason":"hash_mismatch","message":"damaged"}""")
                    return
                }
                placed += "${req.query["name"]} $got $trailer"
                res.json(200, """{"result":"saved","saved_as":"x","bytes":$got}""")
            } catch (e: Throwable) {
                aborted += got
                throw e
            }
        }
    }

    /** A receiver of `FsRoutes` that keeps nothing but the numbers. */
    class CountingReceiver : UploadReceiver {
        val received = AtomicLong()
        val placed = java.util.Collections.synchronizedList(mutableListOf<String>())
        val aborted = java.util.Collections.synchronizedList(mutableListOf<Long>())
        override fun check(m: IncomingFile): FsRefused? = null
        override fun begin(m: IncomingFile) = object : Incoming {
            var got = 0L
            override fun write(b: ByteArray, n: Int) { got += n; received.addAndGet(n.toLong()) }
            override fun commit(sha256: String): Placed {
                placed += "${m.name} $got $sha256"
                return Placed("saved", m.name, true)
            }
            override fun abort() { aborted += got }
        }
    }

    private object Quiet : ShareGate, ShareEvents {
        override fun allow(req: HttpRequest, what: Work) = true
        override fun used(ip: String) {}
        override fun recv(e: RecvEvent) {}
        override fun serving(n: Int) {}
    }

    /** `FsRoutes` as a phone has it, with [to] as its place for files. */
    fun routes(to: UploadReceiver) = FsRoutes({ PcInfo("ferry", 2, "2.3", "T", "phone", id = "0123456789abcdef",
        capabilities = listOf("fs", "upload", "sha256_trailer")) }, { emptyList() }, { null }, to, Quiet, Quiet)

    private fun InputStream.readFully(n: Int): ByteArray {
        val b = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = read(b, got, n - got)
            check(r > 0) { "the body ended without an error" }
            got += r
        }
        return b
    }

    /** Runs [block]; returns the most heap that was still in use right after a garbage collection meanwhile, in MB. */
    fun peakHeapMb(block: () -> Unit): Long {
        val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == MemoryType.HEAP }
        System.gc()
        val peak = AtomicLong(live(pools))
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val t = Thread({
            while (!done.get()) {
                peak.set(maxOf(peak.get(), live(pools)))
                Thread.sleep(20)
            }
        }, "heap-sampler").apply { isDaemon = true; start() }
        try {
            block()
        } finally {
            done.set(true)
            t.join()
        }
        return peak.get() shr 20
    }

    private fun live(pools: List<java.lang.management.MemoryPoolMXBean>): Long = pools.sumOf { it.collectionUsage?.used ?: 0L }
}
