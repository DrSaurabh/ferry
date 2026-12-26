package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.ui.nav.Screen
import app.ferry.ui.reader.OpenPdf
import app.ferry.ui.reader.tv.TvDocState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Ph28b (CS13, B21, design §5.6): the TV opens 20 PDFs in a row (PC-D's `three-pages.pdf`, each shown and left);
 * the renderer and its file descriptor are closed when the document leaves and before the next one opens, so the
 * process's open file descriptors don't grow (no reliance on the garbage collector). Plan lists it as a unit test;
 * `PdfRenderer` exists only on a device, so it runs in the TV suite (build log Ph28b).
 */
@RunWith(AndroidJUnit4::class)
class PdfFdTest {
    private fun fds(): Int = File("/proc/self/fd").list()?.size ?: -1

    @Test
    fun twentyPdfsInARowKeepFileDescriptorsFlat() {
        val t = DocHelpers.launchOnPcD("three-pages.pdf") ?: return
        try {
            val api = (AppGraph.connection.state.value as ConnectionState.Connected).api
            val f = t.vm.outbox.value!!.files.first { it.name == "three-pages.pdf" }
            val url = api.absoluteUrl(f.url)
            fun round(i: Int) {
                t.push(Screen.TvDoc(f.name, url, Screen.TvDoc.PDF))
                SendHelpers.waitUntil("PDF #$i shown (pages=${TvDocState.pages} renders=${TvDocState.renders})", 20_000) {
                    TvDocState.isOpen && TvDocState.pages == 3 && TvDocState.renders >= 1
                }
                assertTrue("one PDF open while shown", OpenPdf.isOpen())
                t.pop()
                SendHelpers.waitUntil("home after PDF #$i", 10_000) { t.screen() is Screen.TvHome && !TvDocState.isOpen }
                SendHelpers.waitUntil("PDF #$i closed when it left", 5_000) { !OpenPdf.isOpen() }
            }
            // Two warm-up rounds (thread pools, the HTTP connection pool, the image cache), then the baseline.
            round(1)
            round(2)
            Thread.sleep(1_000)
            val base = fds()
            for (i in 3..22) round(i)
            Thread.sleep(1_000)
            val after = fds()
            Probe.record("pdf_fds", "after 2 warm-up PDFs: $base open fds; after 20 more: $after")
            assertFalse("no PDF left open", OpenPdf.isOpen())
            // Each leaked renderer would hold one descriptor (20 in all); a few may come and go with sockets.
            assertTrue("open file descriptors grew from $base to $after", after <= base + 5)
        } finally {
            DocHelpers.close()
        }
    }
}
