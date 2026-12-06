package app.ferry.core.upload

import app.ferry.core.net.SentBody
import app.ferry.core.net.StreamingBody
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.HashingSink
import okio.blackholeSink
import okio.buffer

/**
 * 2.2 (S2, M209(1)): upload body = the file bytes of [src] followed by their SHA-256 as 64 lowercase hex
 * characters. Sent with header `X-Ferry-Sha256: trailer`; `Content-Length = size + 64`. The PC hashes while
 * writing its temp file and places the file only if the trailer matches (else `422 hash_mismatch`).
 *
 * The hash is taken from the bytes handed to the socket (a tee of [src]'s output), so it covers exactly what
 * was sent; [src] keeps its [PB1] hold-back, so a growing file still fails before the trailer goes out.
 * [bodyFullySent] becomes true only after the trailer is flushed: before that, the PC has not kept anything.
 */
class TrailerBody(private val src: StreamingBody) : RequestBody(), SentBody {
    @Volatile override var bodyFullySent = false
        private set

    override val bytesSent: Long get() = src.bytesSent

    override fun contentType(): MediaType? = src.contentType()
    override fun contentLength(): Long = src.contentLength() + TRAILER_LEN
    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        val hashing = HashingSink.sha256(blackholeSink())
        val tee = TeeSink(sink, hashing).buffer()
        src.writeTo(tee)
        tee.flush()
        sink.writeUtf8(hashing.hash.hex())
        sink.flush()
        bodyFullySent = true
    }

    /** Writes everything to [main] and a copy to [copy]; flush/close reach [main] only through flush. */
    private class TeeSink(private val main: BufferedSink, private val copy: okio.Sink) : okio.Sink {
        override fun write(source: okio.Buffer, byteCount: Long) {
            val dup = okio.Buffer()
            source.copyTo(dup, 0, byteCount)
            copy.write(dup, byteCount)
            main.write(source, byteCount)
        }
        override fun flush() { main.flush() }
        override fun timeout() = main.timeout()
        override fun close() { flush() }
    }

    companion object {
        const val HEADER = "X-Ferry-Sha256"
        const val HEADER_VALUE = "trailer"
        const val TRAILER_LEN = 64L
    }
}
