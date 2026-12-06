package app.ferry.core.upload

import app.ferry.core.Opened
import app.ferry.core.net.FerryException
import app.ferry.core.net.StreamingBody
import app.ferry.core.sha256
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.random.Random

/** 2.2 S2 / M209(1): the upload body is the file bytes + 64 lowercase hex of their SHA-256. */
class Sha256TrailerTest {
    private val chunk = StreamingBody.CHUNK

    private fun body(bytes: ByteArray, size: Long = bytes.size.toLong(), progress: (Long) -> Unit = {}) =
        TrailerBody(StreamingBody(Opened(ByteArrayInputStream(bytes), size), size, progress))

    @Test
    fun bytesThenHexDigest() {
        for (size in listOf(0, 1, chunk - 1, chunk, 3 * chunk + 7)) {
            val bytes = Random(size).nextBytes(size)
            var last = -1L
            val b = body(bytes) { last = it }
            assertEquals(size + 64L, b.contentLength())
            assertFalse(b.bodyFullySent)
            val sink = Buffer()
            b.writeTo(sink)
            val out = sink.readByteArray()
            assertEquals(size + 64, out.size)
            assertArrayEquals(bytes, out.copyOfRange(0, size))
            val hex = String(out, size, 64, Charsets.US_ASCII)
            assertEquals(sha256(bytes), hex)
            assertEquals(hex.lowercase(), hex)
            assertTrue("size $size: fully sent only after the trailer", b.bodyFullySent)
            assertEquals(size.toLong(), last.coerceAtLeast(0))
            assertEquals(size.toLong(), b.bytesSent)
        }
    }

    @Test
    fun emptyFileDigest() {
        val sink = Buffer()
        body(ByteArray(0)).writeTo(sink)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sink.readUtf8())
    }

    /** [PB1] still holds: a growing file fails before its last byte and before any trailer is written. */
    @Test
    fun growingFileSendsNoTrailer() {
        for (size in listOf(1, chunk, 2 * chunk + 3)) {
            val bytes = Random(size).nextBytes(size + 1)
            val b = body(bytes, size.toLong())
            val sink = Buffer()
            try {
                b.writeTo(sink)
                fail("size $size: expected SourceChanged")
            } catch (e: FerryException.SourceChanged) {
                // expected
            }
            assertFalse(b.bodyFullySent)
            assertTrue("size $size: sink got ${sink.size}", sink.size < size)
        }
    }

    @Test
    fun shortFileSendsNoTrailer() {
        val size = chunk + 10
        val b = body(Random(3).nextBytes(size - 1), size.toLong())
        val sink = Buffer()
        try {
            b.writeTo(sink)
            fail("expected SourceChanged")
        } catch (e: FerryException.SourceChanged) {
            // expected
        }
        assertFalse(b.bodyFullySent)
        assertTrue(sink.size < size)
    }

    @Test
    fun headerConstants() {
        assertEquals("X-Ferry-Sha256", TrailerBody.HEADER)
        assertEquals("trailer", TrailerBody.HEADER_VALUE)
    }
}
