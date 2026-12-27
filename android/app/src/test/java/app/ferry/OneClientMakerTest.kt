package app.ferry

import app.ferry.core.HostPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3 (rule 0, CP322): the app makes its clients for other devices in one place, which gets the id of the device it is for;
 * a client made elsewhere would send files without `X-Ferry-To`. The same for engines (PR3).
 */
class OneClientMakerTest {
    private val files = RepoFiles.kotlinFiles("android/app/src/main/java")
    private fun places(call: String) = files.flatMap { f -> f.readLines().filter { Regex("""\b$call\(""").containsMatchIn(it) && !it.trimStart().startsWith("*") }.map { f.name } }

    @Test fun clientsAreMadeInAppGraphOnly() = assertEquals(listOf("AppGraph.kt"), places("FerryClient"))

    @Test fun enginesAreMadeForATarget() {
        // 2.3 Ph54: the TV sends one file of its own; no queue, no background, so not through SendRuns
        assertEquals(setOf("SendRuns.kt", "TvSend.kt"), places("UploadEngine").toSet())
        assertEquals(2, places("UploadEngine").size)
        val tv = files.first { it.name == "TvSend.kt" }.readText()
        assertTrue("to the device that was picked, by its key", tv.contains("target = UploadTarget(to.key, ") && tv.contains("AppGraph.devices.bind(to.key, ") && tv.contains("AppGraph.devices.find(to.key)"))
        assertTrue("never to the chosen PC", !tv.contains("connection.api") && !tv.contains("pcTarget"))
        assertTrue(files.first { it.name == "SendRuns.kt" }.readText().contains("target = to)"))
    }

    /**
     * Ph49a (rule 0, design §1.7): nothing that sends, waits or resumes reads which PC is chosen or connected: it would send
     * to whatever PC that is at the moment. Ph49b: nor does anything that downloads.
     */
    @Test fun noRunReadsTheChosenPc() {
        val dirs = listOf("send", "queue", "service").map { "android/app/src/main/java/app/ferry/$it" }
        val asks = Regex("""\bconnection\b|chosenName|lastPcName|lastKnown|prefs\.manual|pcTarget|SendTarget|sendDest""")
        fun hits(text: String) = text.lines().filter { asks.containsMatchIn(it) && !it.trimStart().startsWith("*") && !it.trimStart().startsWith("//") }
        val seen = dirs.flatMap { RepoFiles.kotlinFiles(it) }
        assertTrue(seen.map { it.name }.containsAll(listOf("SendRuns.kt", "QueueKeeper.kt", "ResumeSendWorker.kt", "TransferService.kt", "Downloads.kt", "Notifications.kt")))
        val bad = seen.flatMap { f -> hits(f.readText()).map { "${f.name}: ${it.trim()}" } }
        assertEquals(emptyList<String>(), bad)
        assertEquals("the rule bites", 1, hits("val a = AppGraph.connection.api()").size)
    }

    /** The device of a send is fixed when Send is tapped, in the two places where that happens. */
    @Test fun theTargetIsTakenAtTheTapOnly() = assertEquals(setOf("AppGraph.kt", "SendCoordinator.kt", "SendFlow.kt"), places("pcTarget").toSet())

    /** Ph49b: a download can't be started without saying whose file it is, and only [app.ferry.AppGraph] knows the way there. */
    @Test fun everyDownloadNamesItsDevice() {
        val graph = files.first { it.name == "AppGraph.kt" }.readText().substringAfter("downloads = Downloads(").substringBefore("\n        )")
        assertTrue(graph, graph.contains("api = ::apiFor,") && graph.contains("find = { findAgain(it) },"))
        assertEquals(listOf("Downloads.kt"), places("DownloadQueue"))
    }

    @Test fun debugPeersAreReadInDebugBuildsOnly() {
        val main = files.first { it.name == "MainActivity.kt" }.readText()
        assertEquals("at the start and while running", 3, Regex("debugPeersFrom\\(").findAll(main).count())
        assertTrue(main.substringAfter("private fun debugPeersFrom").substringBefore("\n    }").contains("if (BuildConfig.DEBUG)"))
        assertEquals(listOf(HostPort("10.0.2.2", 18775), HostPort("10.0.2.2", 18765)), "10.0.2.2:18775,x, 10.0.2.2:18765".split(',').mapNotNull(HostPort::parse))
    }
}
