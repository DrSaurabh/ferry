package app.ferry.core.it

import app.ferry.core.fs.FsMemory
import app.ferry.core.fs.FsRefused
import app.ferry.core.http.MiniHttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * 2.3 Ph47 (B1, plan §4.3): the PC's real client (`pc/peer.py`, by `tools/peer_ci.py`) against the server of a phone or TV
 * (`FsRoutes`), both ways: it looks into the device and fetches every file with its checksum, and it sends files.
 */
class PeerAgainstFsServerTest {
    private val phone = FsMemory()

    private fun <T> serving(block: (address: String) -> T): T = MiniHttpServer(0).use { s ->
        phone.routes.install(s)
        block("127.0.0.1:${s.start()}")
    }

    private fun peer(vararg args: String) = FerryPcProcess.runScript("tools/peer_ci.py", *args)

    @Test fun thePcLooksInsideAndFetchesEveryFile() {
        phone.source.files[listOf("Diwali", "Rangoli मेला 🎉.jpg")] = ByteArray(300_000) { it.toByte() }
        phone.source.files[listOf("Diwali", "a+b %20 & c.txt")] = "x".toByteArray()
        phone.source.files[listOf("empty.txt")] = ByteArray(0)
        val before = phone.source.files.mapValues { it.value.copyOf() }
        serving { at ->
            val (code, out) = peer("browse", at, "--min", "3")
            assertEquals(out, 0, code)
            assertTrue(out, out.contains("type=phone folders=2 files=3 bytes=300001 ok"))
        }
        assertTrue("nothing changed", before.all { (k, v) -> v.contentEquals(phone.source.files[k]!!) } && before.size == phone.source.files.size)
    }

    @Test fun thePcSendsAndASecondTimeNothingIsDoubled() {
        serving { at ->
            for ((round, result) in listOf("saved", "skipped").withIndex()) {
                val (code, out) = peer("send", "5", at)
                assertEquals("round $round: $out", 0, code)
                assertTrue(out, out.contains("files=5 results=" + List(5) { result }.joinToString(",")))
            }
        }
        assertEquals((1..5).map { "from-pc-%02d.bin".format(it) }, phone.inbox.files.keys.toList())
        for (i in 1..5) {
            val block = MessageDigest.getInstance("SHA-256").digest("peer_ci $i".toByteArray())
            val want = ByteArray(32_000 * i) { block[it % 32] }
            assertTrue("file $i byte for byte", want.contentEquals(phone.inbox.files["from-pc-%02d.bin".format(i)]!!))
        }
        assertEquals(0, phone.inbox.aborted.get())
        assertEquals(listOf("CI host"), phone.inbox.seen.map { it.fromName }.distinct())
        assertEquals("the date came with it", 1_700_000_001_000L, phone.inbox.seen.first().mtimeMs)
    }

    @Test fun aRefusalIsAReasonNotAHalfFile() {
        phone.inbox.refuse = FsRefused(403, "no_access")
        serving { at ->
            val (code, out) = peer("send", "1", at)
            assertEquals(1, code)
            assertTrue(out, out.contains("no_access"))
        }
        assertTrue(phone.inbox.files.isEmpty())
        assertEquals(0, phone.inbox.begun.get())
    }

    @Test fun aClosedPhoneIsNotFound() {
        phone.open = false
        serving { at ->
            val (code, out) = peer("browse", at)
            assertEquals(1, code)
            assertTrue(out, out.contains("nobody with an id answers"))
        }
    }
}
