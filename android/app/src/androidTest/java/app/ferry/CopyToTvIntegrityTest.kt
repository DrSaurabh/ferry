package app.ferry

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.CastFile
import app.ferry.core.cast.CastFileServer
import app.ferry.core.cast.ReceivedFiles
import app.ferry.core.http.BytesRangeSource
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CopyInfo
import app.ferry.core.util.Hex
import app.ferry.probe.Probe
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.TvCopy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Phone and TV suites, 2.2 Ph32 (S2 phone → TV, B386; plan §1 row S2 `CopyToTvIntegrityTest`): a copy whose bytes don't
 * match the phone's `X-Ferry-Sha256` is downloaded once more, then refused (`verify dir=copy result=mismatch` twice,
 * `failed`, `copy … result=failed why=failed`); a copy without the header (a phone that didn't hash it) is not kept
 * (`why=no_hash`). Nothing is left in `files/received/` either way (no part file).
 */
@RunWith(AndroidJUnit4::class)
class CopyToTvIntegrityTest {
    private val ctx get() = Probe.context
    private val dir get() = ReceivedFiles.dir(ctx.filesDir)

    /** Later classes in the same process must not find a copy overlay or received files. */
    @After fun forget() {
        TvCopy.resetForTest()
        dir.deleteRecursively()
    }

    private fun copy(f: CastFile): CopyInfo {
        val srv = CastFileServer(listOf(f), port = 0, portFallback = 0)
        srv.start()
        try {
            val before = TvCopy.info.value?.id ?: 0
            runBlocking {
                CastClient(AppGraph.httpClient(), CastHelpers.loopback)
                    .cast(CastRequest(CastRequest.COPY, "Test phone", 5_000, 0, listOf(CastItem(srv.urlFor(0, "127.0.0.1"), f.name, f.mime, f.source.length))))
            }
            SendHelpers.waitUntil("copy of ${f.name} done", 60_000) { TvCopy.info.value.let { it != null && it.id > before && it.done } }
            return TvCopy.info.value!!
        } finally {
            srv.close()
        }
    }

    @Test
    fun damagedOrUncheckedCopiesAreNotKept() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val i = Intent(ctx, MainActivity::class.java).putExtra(DeviceMode.EXTRA_CAST_RECEIVER, true)
        ActivityScenario.launch<MainActivity>(i).use {
            SendHelpers.waitUntil("cast receiver listening", 15_000) { CastReceiverHost.listening }
            dir.deleteRecursively()
            TvCopy.resetForTest()
            val bytes = Random(11).nextBytes(120_000)
            val wrong = Hex.encode(MessageDigest.getInstance("SHA-256").digest(bytes + byteArrayOf(1)))

            val bad = copy(CastFile("damaged.pdf", "application/pdf", BytesRangeSource(bytes, "d1"), sha256 = wrong))
            Probe.record("copy_damaged", bad)
            assertEquals(CopyInfo.FAILED, bad.state)
            assertEquals("failed", bad.why)
            val lines = AppGraph.ringLog.snapshot().filter { it.contains("verify dir=copy") && it.contains("name=damaged.pdf") }
            assertEquals("mismatch, mismatch, failed: $lines", 2, lines.count { it.contains("result=mismatch") })
            assertTrue(lines.any { it.contains("result=failed") })
            assertTrue(SendHelpers.logged("copy kind=copy result=failed"))

            val unchecked = copy(CastFile("unchecked.pdf", "application/pdf", BytesRangeSource(bytes, "u1")))
            Probe.record("copy_unchecked", unchecked)
            assertEquals(CopyInfo.FAILED, unchecked.state)
            assertEquals("no_hash", unchecked.why)

            val left = dir.listFiles()?.map { it.name }.orEmpty()
            assertTrue("nothing kept, no part file: $left", left.isEmpty())
        }
    }
}
